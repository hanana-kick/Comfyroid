import Foundation

public enum AssetChange: Sendable {
    case rename(String), delete, transfer
}

extension ComfyClient {
    public func changeAsset(_ file: Item, in library: Library, change: AssetChange) async throws -> String? {
        guard file.kind == .asset, file.canRemove, let version = file.version else { throw ClientError.unexpected }
        var body: [String: Any] = ["filename": file.name, "subfolder": (file.path as NSString).deletingLastPathComponent,
                                   "type": library.rawValue, "version": version]
        var endpoint = "asset"
        var result: String?
        switch change {
        case .rename(let name):
            guard library != .input, !name.contains("/"), !name.contains("\\"),
                  (name as NSString).pathExtension.lowercased() == (file.name as NSString).pathExtension.lowercased()
            else { throw FlowError("파일 확장자를 유지하세요.") }
            body["new_name"] = name
            result = library.rawValue + "/" + String(file.path.dropLast(file.name.count)) + name
        case .delete: body["delete"] = true
        case .transfer:
            endpoint = "transfer"
            body["action"] = library == .archive ? "restore" : "archive"
        }
        let reply = try object(await post(base.appending(path: "comfyroid/" + endpoint),
                                          data: JSONSerialization.data(withJSONObject: body)))
        guard reply["success"] as? Bool == true else { throw ClientError.unexpected }
        if case .transfer = change {
            guard let dest = reply["file"] as? [String: Any], let type = dest["type"] as? String,
                  let folder = dest["subfolder"] as? String else { throw ClientError.unexpected }
            result = [type, folder, file.name].filter { !$0.isEmpty }.joined(separator: "/")
        }
        return result
    }

    public func clearAssets(_ files: [Item], in library: Library) async throws {
        guard [.output, .input].contains(library), let snapshot = files.first?.snapshot,
              files.allSatisfy({ $0.kind == .asset && $0.canRemove && $0.snapshot == snapshot }) else {
            throw ClientError.unexpected
        }
        let body: [String: Any] = ["type": library.rawValue, "count": files.count,
                                   "snapshot": snapshot, "confirm": "delete-all"]
        let reply = try object(await post(base.appending(path: "comfyroid/delete-all"),
                                          data: JSONSerialization.data(withJSONObject: body)))
        guard reply["success"] as? Bool == true, reply["deleted"] as? Int == files.count else {
            throw FlowError("삭제 결과가 다릅니다. 목록을 새로고침하세요.")
        }
    }

    private func create(_ url: URL, data: Data) async throws {
        _ = try await post(url.appending(queryItems: [.init(name: "overwrite", value: "false")]), data: data)
    }

    public func createFolder(_ path: String) async throws {
        try await create(userFileURL(path + "/comfyroid.folder"), data: Data())
    }

    func moveURL(_ path: String, to target: String) throws -> URL {
        guard let destination = try graphURL(target).path(percentEncoded: true).split(separator: "/").last,
              let url = URL(string: try graphURL(path).absoluteString + "/move/" + destination) else {
            throw ClientError.invalidAddress
        }
        return url
    }

    public func moveWorkflow(_ path: String, to target: String) async throws {
        try await create(moveURL(path, to: target), data: Data())
    }

    public func deleteWorkflow(_ path: String) async throws {
        var request = URLRequest(url: try graphURL(path))
        request.httpMethod = "DELETE"
        let (_, response) = try await URLSession.shared.data(for: request, delegate: WriteDelegate())
        guard let http = response as? HTTPURLResponse else { throw ClientError.unexpected }
        guard (200..<300).contains(http.statusCode) else { throw ClientError.status(http.statusCode) }
    }

    public func exportWorkflow(_ path: String, to url: URL) async throws {
        let data = try await fetch(graphURL(path))
        _ = try object(data)
        try data.write(to: url, options: .atomic)
    }

    public func importWorkflow(_ file: URL, path: String, register: Bool) async throws {
        let stream = try FileHandle(forReadingFrom: file)
        defer { try? stream.close() }
        let limit = 8 * 1024 * 1024
        guard let data = try stream.read(upToCount: limit + 1), data.count <= limit else {
            throw FlowError("8 MiB 이하의 워크플로우를 선택하세요.")
        }
        let source = try object(data)
        var ids = Set<String>()
        guard let nodes = source["nodes"] as? [[String: Any]], !nodes.isEmpty,
              nodes.allSatisfy({ node in
                  let id = text(node["id"])
                  return !id.isEmpty && ids.insert(id).inserted && !(node["type"] as? String ?? "").isEmpty
              }) else { throw FlowError("워크플로우의 노드를 확인하세요.") }
        var output = data
        if register {
            let workflow = try Workflow(path: path, source: data, schemas: [:])
            if !workflow.registered { output = try workflow.updated(FlowLayout()) }
        }
        try await create(graphURL(path), data: output)
    }

    public func unregister(_ path: String) async throws {
        let url = try graphURL(path)
        let source = try object(await fetch(url))
        let updated = try Self.removingLayout(source)
        guard try (object(await fetch(url)) as NSDictionary).isEqual(to: source) else {
            throw FlowError("서버 파일이 변경되었습니다. 다시 시도하세요.")
        }
        _ = try await post(url.appending(queryItems: [.init(name: "overwrite", value: "true")]),
                           data: JSONSerialization.data(withJSONObject: updated))
        guard try (object(await fetch(url)) as NSDictionary).isEqual(to: updated) else {
            throw FlowError("저장 결과가 다릅니다. 서버 파일을 확인하세요.")
        }
    }

    static func removingLayout(_ source: [String: Any]) throws -> [String: Any] {
        var root = source
        guard var extra = root["extra"] as? [String: Any],
              var namespace = extra["comfyroid"] as? [String: Any],
              namespace.removeValue(forKey: "appFlow") != nil else { throw ClientError.unexpected }
        extra["comfyroid"] = namespace.isEmpty ? nil : namespace
        root["extra"] = extra
        return root
    }
}

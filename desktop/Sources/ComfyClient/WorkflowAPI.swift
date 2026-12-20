import Foundation
import UniformTypeIdentifiers

private final class WriteDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

extension ComfyClient {
    private func fetch(_ url: URL) async throws -> Data {
        let (data, response) = try await URLSession.shared.data(for: URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData))
        guard let http = response as? HTTPURLResponse else { throw ClientError.unexpected }
        guard (200..<300).contains(http.statusCode) else { throw ClientError.status(http.statusCode) }
        return data
    }

    public func workflow(_ path: String) async throws -> Workflow {
        let source = try await fetch(graphURL(path))
        let json = try object(source)
        let subgraphs = Compiler.subgraphs(json)
        let types = ([json] + subgraphs).flatMap { ($0["nodes"] as? [Object] ?? []).compactMap { $0["type"] as? String } }
        var pending = Set(types).subtracting(Compiler.virtual).subtracting(subgraphs.map { text($0["id"]) }).makeIterator()
        var schemas: [String: Data] = [:]
        try await withThrowingTaskGroup(of: (String, Data?).self) { tasks in
            func add(_ type: String) {
                tasks.addTask {
                    guard !type.isEmpty, type != ".", type != ".." else { return (type,nil) }
                    let url = base.appending(path: "object_info").appending(component: type)
                    do {
                        let data = try await fetch(url)
                        guard let schema = try object(data)[type] as? Object else { return (type,nil) }
                        return (type, try JSONSerialization.data(withJSONObject: schema))
                    } catch {
                        try Task.checkCancellation()
                        return (type,nil)
                    }
                }
            }
            for _ in 0..<5 { if let type = pending.next() { add(type) } }
            for try await (type, schema) in tasks {
                schemas[type] = schema
                if let type = pending.next() { add(type) }
            }
        }
        try Task.checkCancellation()
        return try Workflow(path: path, source: source, schemas: schemas)
    }

    private func post(_ url: URL, data: Data, contentType: String = "application/json") async throws -> Data {
        var request = URLRequest(url: url, timeoutInterval: 120)
        request.httpMethod = "POST"
        request.setValue(contentType, forHTTPHeaderField: "Content-Type")
        let (response, status) = try await URLSession.shared.upload(for: request, from: data, delegate: WriteDelegate())
        guard let http = status as? HTTPURLResponse else { throw ClientError.unexpected }
        let json = try? object(response)
        let errors = json?["node_errors"] as? [String: Object]
        let first = errors?.first
        let reason = (first?.value["errors"] as? [Object])?.first ?? json?["error"] as? Object
        let detail = [text(reason?["message"]),text(reason?["details"])].filter { !$0.isEmpty }.joined(separator: " · ")
        if !(200..<300).contains(http.statusCode) || reason != nil {
            if !detail.isEmpty { throw FlowError((first.map { "#\($0.key) " } ?? "") + String(detail.prefix(400))) }
            throw ClientError.status(http.statusCode)
        }
        return response
    }

    public func save(_ layout: FlowLayout, for workflow: Workflow) async throws -> Workflow {
        let url = try graphURL(workflow.path)
        let updated = try workflow.updated(layout)
        let latest = try await fetch(url)
        guard try (object(latest) as NSDictionary).isEqual(to: object(workflow.source)) else {
            throw FlowError("서버 파일이 변경되었습니다. 새로고침 후 다시 편집하세요.")
        }
        _ = try await post(url.appending(queryItems: [.init(name:"overwrite",value:"true")]), data: updated)
        let verified = try await fetch(url)
        guard try (object(verified) as NSDictionary).isEqual(to: object(updated)) else {
            throw FlowError("서버에 저장된 결과가 다릅니다. 원본을 확인하세요.")
        }
        return try Workflow(path: workflow.path, source: verified, schemas: workflow.schemas)
    }

    public func enqueue(_ workflow: Workflow, values: [String:String], archiveAlbum: Bool = false) async throws -> String {
        let body = try workflow.request(values, archiveAlbum: archiveAlbum)
        if archiveAlbum {
            let schema = try await fetch(base.appending(path: "object_info/ComfyroidAlbum"))
            guard try object(schema)["ComfyroidAlbum"] != nil else {
                throw FlowError("자동 보관에는 ComfyUI-Comfyroid 확장 업데이트와 서버 재시작이 필요합니다. 원본을 유지하려면 자동 보관을 끄세요.")
            }
        }
        let result = try await post(base.appending(path: "prompt"), data: body)
        guard let id = try object(result)["prompt_id"] as? String, !id.isEmpty else {
            throw FlowError("작업 ID가 없습니다. 다시 실행하기 전에 큐를 확인하세요.")
        }
        return id
    }

    public func upload(_ file: URL) async throws -> String {
        try await upload(file, name: file.lastPathComponent, target: .input, folder: "")
    }

    private func upload(_ file: URL, name: String, target: Library, folder: String) async throws -> String {
        let boundary = UUID().uuidString
        guard !name.isEmpty, !name.contains(where: { $0.isNewline || "\"\\:".contains($0) }) else {
            throw FlowError("파일 이름을 확인하세요.")
        }
        let mime = UTType(filenameExtension: (name as NSString).pathExtension)?.preferredMIMEType ?? "application/octet-stream"
        var body = Data()
        for (key,value) in [("type",target.rawValue),("overwrite","false"),("subfolder",folder)] {
            body.append(Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(key)\"\r\n\r\n\(value)\r\n".utf8))
        }
        body.append(Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"image\"; filename=\"\(name)\"\r\nContent-Type: \(mime)\r\n\r\n".utf8))
        body.append(try Data(contentsOf: file, options: .mappedIfSafe))
        body.append(Data("\r\n--\(boundary)--\r\n".utf8))
        let reply = try await post(base.appending(path: "upload/image"), data: body, contentType: "multipart/form-data; boundary=\(boundary)")
        let data = try object(reply)
        guard data["type"] as? String == target.rawValue, let filename = data["name"] as? String,
              !filename.contains("/") else { throw ClientError.unexpected }
        let path = [text(data["subfolder"]), filename].filter { !$0.isEmpty }.joined(separator: "/")
        guard path.components(separatedBy: "/").allSatisfy({ !$0.isEmpty && $0 != "." && $0 != ".." && !$0.contains("\\") }) else {
            throw ClientError.unexpected
        }
        return path
    }
}

public enum AlbumAsset: String, Sendable {
    case songs
    case cover = "cover_file"

    public var destination: Library { self == .songs ? .output : .input }

    public func accepts(_ name: String) -> Bool {
        let ext = (name as NSString).pathExtension.lowercased()
        return self == .songs ? ext == "song" : ["jpg", "jpeg", "png", "webp"].contains(ext)
    }

    public func directPath(_ item: Item, from source: Library) -> String? {
        guard destination == source, accepts(item.name) else { return nil }
        if self == .songs {
            guard item.name.hasSuffix(".song") else { return nil }
            // Bare names resolve under music_prod_v11f in HanaMusic.
            if !item.path.contains("/") { return "./" + item.path }
        }
        return item.path
    }

    public func key(_ path: String) -> String {
        guard self == .songs else { return path }
        if path.hasPrefix("./") { return String(path.dropFirst(2)) }
        return path.contains("/") ? path : "music_prod_v11f/" + path
    }
}

extension ComfyClient {
    public func albumPath(_ item: Item, from source: Library, for role: AlbumAsset) async throws -> String {
        guard role.accepts(item.name), [.output, .input, .archive].contains(source),
              !item.path.contains(where: { $0.isNewline }), !item.name.contains("/") else {
            throw FlowError("지원하지 않는 앨범 파일입니다.")
        }
        if let direct = role.directPath(item, from: source) { return direct }
        let folder = (item.path as NSString).deletingLastPathComponent
        let body = ["type": source.rawValue, "filename": item.name, "subfolder": folder, "version": item.version ?? ""]
        do {
            let reply = try await post(base.appending(path: "comfyroid/album-asset"),
                                       data: JSONSerialization.data(withJSONObject: body))
            let file = try object(reply)
            guard file["type"] as? String == role.destination.rawValue,
                  let name = file["filename"] as? String, role.accepts(name), !name.contains("/"),
                  let dir = file["subfolder"] as? String, dir.hasPrefix("ComfyroidAlbums/"),
                  !dir.split(separator: "/").contains("..") else { throw ClientError.unexpected }
            return dir + "/" + name
        } catch ClientError.status(let code) where code == 404 || code == 405 {
            // Older extensions can still use the standard upload route for small files.
            let size = item.version?.split(separator: ":").dropFirst().first.flatMap { Int64($0) }
            let limit = 99 * 1024 * 1024
            let tooLarge = FlowError("대용량 파일을 복사하려면 ComfyUI-Comfyroid 확장을 업데이트하고 서버를 재시작하세요.")
            if let size, size > limit { throw tooLarge }
            let url = assetURL(source, item.name, folder, original: true)
            let (temp, response) = try await URLSession.shared.download(from: url, delegate: WriteDelegate())
            defer { try? FileManager.default.removeItem(at: temp) }
            guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw ClientError.unexpected }
            let bytes = try temp.resourceValues(forKeys: [.fileSizeKey]).fileSize
            guard let bytes, bytes <= limit else { throw tooLarge }
            guard size == nil || Int64(bytes) == size else { throw FlowError("파일이 변경되었습니다. 다시 선택하세요.") }
            let name = role == .songs ? String(item.name.dropLast(5)) + ".song" : item.name
            try Task.checkCancellation()
            return try await upload(temp, name: name, target: role.destination, folder: "ComfyroidAlbums")
        }
    }
}

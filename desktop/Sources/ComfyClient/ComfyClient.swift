import Foundation

public enum Library: String, CaseIterable, Identifiable, Sendable {
    case app, workflow, queue, output, input, archive
    public var id: String { rawValue }
    public var isFlow: Bool { self == .app || self == .workflow }
}

public struct Item: Identifiable, Sendable {
    public enum Kind: Sendable { case folder, flow, asset, job }
    public let id: String
    public var name: String
    public let kind: Kind
    public var subtitle: String = ""
    public var path: String = ""
    public var preview: URL?
    public var original: URL?
    public var modified: Date?
    public var version: String?
    public var canRemove = false
    public var snapshot: String?
}

public struct Graph: Sendable {
    public let name: String?
    public let isApp: Bool
    public let nodes: [String]
    public let links: Int
}

public enum ClientError: LocalizedError {
    case invalidAddress, unexpected, status(Int)
    public var errorDescription: String? {
        switch self {
        case .invalidAddress: "HTTP 또는 HTTPS 서버 주소를 입력하세요."
        case .unexpected: "ComfyUI 응답을 읽을 수 없습니다."
        case .status(let code): "서버 응답 오류 (HTTP \(code))"
        }
    }
}

public struct ComfyClient: Sendable {
    public let base: URL
    let clientID: String
    public init(_ address: String, clientID: String = UUID().uuidString) throws {
        self.clientID = clientID
        var raw = address.trimmingCharacters(in: .whitespacesAndNewlines)
        if !raw.contains("://") { raw = "http://" + raw }
        guard let url = URL(string: raw), ["https", "http"].contains(url.scheme?.lowercased()),
              let host = url.host, !host.isEmpty, url.user == nil, url.password == nil,
              url.query == nil, url.fragment == nil else { throw ClientError.invalidAddress }
        base = url
    }

    private typealias Object = [String: Any]

    private func read(_ url: URL) async throws -> Any {
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 20)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw ClientError.unexpected }
        guard (200..<300).contains(http.statusCode) else { throw ClientError.status(http.statusCode) }
        try Task.checkCancellation()
        return try JSONSerialization.jsonObject(with: data)
    }

    public func list(_ library: Library, folder: String = "") async throws -> [Item] {
        switch library {
        case .app, .workflow:
            let files = try await workflows(folder)
            guard library == .app else { return files }
            var result = files.filter { $0.kind == .folder }
            var pending = files.filter { $0.kind == .flow }.makeIterator()
            try await withThrowingTaskGroup(of: Item?.self) { group in
                func add(_ item: Item) {
                    group.addTask {
                        let graph: Graph
                        do { graph = try await self.graph(item.path) }
                        catch ClientError.unexpected { return nil }
                        catch is DecodingError { return nil }
                        guard graph.isApp else { return nil }
                        return Item(id: item.id, name: graph.name ?? item.name, kind: .flow,
                                    subtitle: item.name, path: item.path)
                    }
                }
                for _ in 0..<4 { if let file = pending.next() { add(file) } }
                for try await entry in group {
                    if let entry { result.append(entry) }
                    if let file = pending.next() { add(file) }
                }
            }
            return result.sorted(by: Self.order)
        case .queue:
            guard let json = try await read(base.appending(path: "queue")) as? Object else {
                throw ClientError.unexpected
            }
            var jobs: [Item] = []
            for (key, label) in [("queue_running", "실행 중"), ("queue_pending", "대기 중")] {
                for row in json[key] as? [[Any]] ?? [] where row.count >= 2 {
                    guard let id = row[1] as? String else { continue }
                    jobs.append(Item(id: id, name: "작업 #\(row[0])", kind: .job, subtitle: label, path: id))
                }
            }
            return jobs
        default:
            let url = base.appending(path: "comfyroid/assets").appending(queryItems: [.init(name: "type", value: library.rawValue)])
            guard let obj = try await read(url) as? Object, let files = obj["files"] as? [Object] else {
                throw ClientError.unexpected
            }
            return files.compactMap { file in
                guard let name = file["filename"] as? String, let folder = file["subfolder"] as? String else { return nil }
                let path = folder.isEmpty ? name : folder + "/" + name
                let ext = (name as NSString).pathExtension.lowercased()
                let original = assetURL(library, name, folder, original: true)
                let date = (file["modified"] as? NSNumber).map { Date(timeIntervalSince1970: $0.doubleValue / 1000) }
                return Item(id: path, name: name, kind: .asset, subtitle: ext.uppercased(), path: path,
                            preview: assetURL(library, name, folder), original: original, modified: date, version: file["version"] as? String,
                            canRemove: obj["can_remove"] as? Bool == true, snapshot: obj["snapshot"] as? String)
            }
        }
    }

    public func assetURL(_ library: Library, _ name: String, _ folder: String, original: Bool = false) -> URL {
        let endpoint = !original && name.lowercased().hasSuffix(".song") ? "comfyroid/song" :
            (library == .archive ? "comfyroid/archive" : "view")
        // Literal plus signs must survive query parsing on the Python server.
        let url = base.appending(path: endpoint).appending(queryItems: [
            .init(name: "filename", value: name), .init(name: "subfolder", value: folder),
            .init(name: "type", value: library.rawValue)
        ])
        var parts = URLComponents(url: url, resolvingAgainstBaseURL: false)
        parts?.percentEncodedQuery = url.query(percentEncoded: true)?.replacingOccurrences(of: "+", with: "%2B")
        return parts?.url ?? url
    }

    private static func order(_ a: Item, _ b: Item) -> Bool {
        if a.kind != b.kind { return a.kind == .folder }
        return a.name.localizedStandardCompare(b.name) == .orderedAscending
    }

    private func workflows(_ folder: String) async throws -> [Item] {
        let prefix = folder.isEmpty ? "" : folder + "/"
        let path = folder.isEmpty ? "workflows" : "workflows/" + folder
        let url = base.appending(path: "v2/userdata").appending(queryItems: [.init(name: "path", value: path)])
        var rows: [Object]
        do {
            guard let data = try await read(url) as? [Object] else { throw ClientError.unexpected }
            rows = data
        } catch ClientError.status(404) {
            let legacy = base.appending(path: "userdata").appending(queryItems: [
                .init(name: "dir", value: "workflows"), .init(name: "recurse", value: "true")])
            guard let paths = try await read(legacy) as? [String] else { throw ClientError.unexpected }
            rows = paths.filter { $0.hasPrefix(prefix) }.compactMap {
                let rest = $0.dropFirst(prefix.count)
                guard let first = rest.split(separator: "/").first else { return nil }
                return ["name": String(first), "type": rest.contains("/") ? "directory" : "file"]
            }
        }
        var seen = Set<String>()
        return rows.compactMap { row in
            guard let name = row["name"] as? String, !name.contains("/"), !name.contains("\\"),
                  !name.isEmpty, name != ".", name != ".." else { return nil }
            let full = prefix + name
            if let actual = row["path"] as? String,
               ![name, full, "workflows/" + full].contains(actual.trimmingCharacters(in: CharacterSet(charactersIn: "/"))) {
                return nil
            }
            let directory = row["type"] as? String == "directory"
            guard directory || name.lowercased().hasSuffix(".json"), seen.insert(full).inserted else { return nil }
            return Item(id: full, name: directory ? name : String(name.dropLast(5)),
                        kind: directory ? .folder : .flow, path: full)
        }.sorted(by: Self.order)
    }

    public func graphURL(_ path: String) throws -> URL {
        guard path.lowercased().hasSuffix(".json") else { throw ClientError.invalidAddress }
        return try userFileURL(path)
    }

    func userFileURL(_ path: String) throws -> URL {
        let segments = path.components(separatedBy: "/")
        guard path.rangeOfCharacter(from: .controlCharacters) == nil, !path.contains("\\"),
              path.range(of: "%[a-fA-F0-9]{2}", options: .regularExpression) == nil,
              segments.allSatisfy({ !$0.isEmpty && $0 != "." && $0 != ".." }),
              var parts = URLComponents(url: base.appending(path: "userdata"), resolvingAgainstBaseURL: false),
              let encoded = ("workflows/" + path).addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: ".-_~"))) else {
            throw ClientError.invalidAddress
        }
        parts.percentEncodedPath += "/" + encoded
        guard let url = parts.url else { throw ClientError.invalidAddress }
        return url
    }

    public func graph(_ path: String) async throws -> Graph {
        guard let json = try await read(graphURL(path)) as? Object else { throw ClientError.unexpected }
        return Self.parseGraph(json)
    }

    static func parseGraph(_ json: [String: Any]) -> Graph {
        let space = (json["extra"] as? Object)?["comfyroid"] as? Object
        let layout = space?["appFlow"] as? Object
        let valid = layout?["version"] as? Int == 1 && layout?["sections"] is [Object]
        let name = layout?["name"] as? String
        let nodes = (json["nodes"] as? [Object] ?? []).map { node in
            let title = node["title"] as? String ?? node["type"] as? String ?? "노드"
            return "#\(node["id"] ?? "?")   \(title)"
        }
        return Graph(name: name?.isEmpty == false ? name : nil, isApp: valid, nodes: nodes,
                     links: (json["links"] as? [Any])?.count ?? 0)
    }
}

extension Item {
    // Keep the original asset paths for playback and for the flat album picker.
    public static func archiveContents(_ items: [Item], folder: String, searching: Bool) -> [Item] {
        let prefix = "output/albums/"
        if !folder.isEmpty {
            return items.filter { $0.path.hasPrefix(prefix + folder + "/") }
                .sorted { $0.path.localizedStandardCompare($1.path) == .orderedAscending }
        }
        if searching { return items }
        var seen = Set<String>()
        return items.compactMap { item in
            guard item.path.hasPrefix(prefix) else { return item }
            let parts = item.path.dropFirst(prefix.count).split(separator: "/")
            guard parts.count > 1 else { return item }
            let name = String(parts[0])
            guard seen.insert(name).inserted else { return nil }
            return Item(id: prefix + name + "/", name: name, kind: .folder, subtitle: "앨범", path: name)
        }
    }
}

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

    public func enqueue(_ workflow: Workflow, values: [String:String]) async throws -> String {
        let body = try workflow.request(values)
        let result = try await post(base.appending(path: "prompt"), data: body)
        guard let id = try object(result)["prompt_id"] as? String, !id.isEmpty else {
            throw FlowError("작업 ID가 없습니다. 다시 실행하기 전에 큐를 확인하세요.")
        }
        return id
    }

    public func upload(_ file: URL) async throws -> String {
        let boundary = UUID().uuidString
        let name = file.lastPathComponent
        guard !name.isEmpty, !name.contains(where: { $0.isNewline || "\"\\:".contains($0) }) else {
            throw FlowError("파일 이름을 확인하세요.")
        }
        let mime = UTType(filenameExtension: file.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
        var body = Data()
        for (key,value) in [("type","input"),("overwrite","false")] {
            body.append(Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(key)\"\r\n\r\n\(value)\r\n".utf8))
        }
        body.append(Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"image\"; filename=\"\(name)\"\r\nContent-Type: \(mime)\r\n\r\n".utf8))
        body.append(try Data(contentsOf: file, options: .mappedIfSafe))
        body.append(Data("\r\n--\(boundary)--\r\n".utf8))
        let reply = try await post(base.appending(path: "upload/image"), data: body, contentType: "multipart/form-data; boundary=\(boundary)")
        let data = try object(reply)
        guard data["type"] as? String == "input", let filename = data["name"] as? String,
              !filename.contains("/") else { throw ClientError.unexpected }
        let path = [text(data["subfolder"]), filename].filter { !$0.isEmpty }.joined(separator: "/")
        guard path.components(separatedBy: "/").allSatisfy({ !$0.isEmpty && $0 != "." && $0 != ".." && !$0.contains("\\") }) else {
            throw ClientError.unexpected
        }
        return path
    }
}

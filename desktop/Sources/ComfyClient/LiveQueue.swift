import Foundation

public struct JobProgress: Sendable {
    public let id: String
    public let node: String
    public let value: Double
    public let max: Double

    public init?(_ message: String) {
        guard let event = try? object(Data(message.utf8)), event["type"] as? String == "progress",
              let data = event["data"] as? [String: Any], let id = data["prompt_id"] as? String,
              let value = data["value"] as? Double, let max = data["max"] as? Double, max > 0 else { return nil }
        self.id = id
        self.node = text(data["node"])
        self.value = min(max, Swift.max(0, value))
        self.max = max
    }
}

extension ComfyClient {
    public func observe(_ receive: @MainActor @Sendable (String, JobProgress?) -> Void) async throws {
        var parts = URLComponents(url: base.appending(path: "ws"), resolvingAgainstBaseURL: false)
        parts?.scheme = base.scheme?.lowercased() == "https" ? "wss" : "ws"
        parts?.queryItems = [.init(name: "clientId", value: clientID)]
        guard let url = parts?.url else { throw ClientError.invalidAddress }
        let socket = URLSession.shared.webSocketTask(with: url)
        socket.resume()
        defer { socket.cancel(with: .goingAway, reason: nil) }
        try await withTaskCancellationHandler {
            while !Task.isCancelled {
                guard case .string(let message) = try await socket.receive(),
                      let event = try? object(Data(message.utf8)), let type = event["type"] as? String else { continue }
                try Task.checkCancellation()
                await receive(type, type == "progress" ? JobProgress(message) : nil)
            }
        } onCancel: { socket.cancel(with: .goingAway, reason: nil) }
    }
}

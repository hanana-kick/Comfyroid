import Foundation
import Testing
@testable import ComfyClient

private func fixture(_ name: String) throws -> [String: Any] {
    var root = URL(fileURLWithPath: #filePath)
    for _ in 0..<4 { root.deleteLastPathComponent() }
    let data = try Data(contentsOf: root.appending(path: "shared/contracts/\(name).json"))
    return try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
}

@Test func graph() throws {
    let graph = ComfyClient.parseGraph(try fixture("workflow"))
    #expect(graph.isApp)
    #expect(graph.name == "Audio • Sample")
    #expect(graph.nodes.count == 2 && graph.links == 1)
    #expect(!ComfyClient.parseGraph([:]).isApp)
}

@Test func song() throws {
    let client = try ComfyClient("localhost:8188")
    let item = try #require(try fixture("song") as? [String: String])
    let type = try #require(Library(rawValue: item["type"] ?? ""))
    let file = try #require(item["filename"])
    let folder = try #require(item["subfolder"])
    let preview = client.assetURL(type, file, folder)
    #expect(preview.path == "/comfyroid/song")
    #expect(preview.absoluteString.contains("A%2BB%20%231.song"))
    #expect(URLComponents(url: preview, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "subfolder" }?.value == folder)
    #expect(client.assetURL(type, file, folder, original: true).path == "/comfyroid/archive")
}

@Test func addresses() throws {
    let client = try ComfyClient("https://localhost:8188/base/")
    #expect(try client.graphURL("audio/A + B.json").absoluteString == "https://localhost:8188/base/userdata/workflows%2Faudio%2FA%20%2B%20B.json")
    #expect(throws: ClientError.self) { try client.graphURL("../sample.json") }
    #expect(throws: ClientError.self) { try ComfyClient("file:///tmp") }
    #expect(throws: ClientError.self) { try ComfyClient("http://name:secret@localhost") }
}

@Test(.enabled(if: ProcessInfo.processInfo.environment["COMFYROID_DEMO"] == "1"))
func previewDemo() async throws {
    let client = try ComfyClient("http://127.0.0.1:18468")
    for tab in Library.allCases {
        let rows = try await client.list(tab)
        if tab == .output { #expect(!rows.isEmpty) }
    }
}

@Test func manageWorkflows() throws {
    let client = try ComfyClient("localhost:8188/base")
    let url = try client.moveURL("a b.json", to: "music/a +.json")
    #expect(url.path(percentEncoded: true) == "/base/userdata/workflows%2Fa%20b.json/move/workflows%2Fmusic%2Fa%20%2B.json")
    #expect(throws: ClientError.self) { try client.moveURL("A.json", to: "../B.json") }
    #expect(throws: ClientError.self) { try client.userFileURL("a/%2f/comfyroid.folder") }
    var source = try fixture("workflow")
    source["extra"] = ["comfyroid": ["appFlow": ["version": 1], "keep": 1], "other": true] as [String: Any]
    let updated = try ComfyClient.removingLayout(source)
    let extra = try #require(updated["extra"] as? [String: Any])
    #expect(extra["other"] as? Bool == true)
    #expect(extra["comfyroid"] as? [String: Int] == ["keep": 1])
    #expect(ComfyClient.parseGraph(updated).nodes.count == 2)
}

@Test func queueProgress() throws {
    let event = #"{"type":"progress","data":{"prompt_id":"p","node":42,"value":2,"max":5}}"#
    let state = try #require(JobProgress(event))
    #expect(state.id == "p" && state.node == "42" && state.value == 2 && state.max == 5)
    #expect(JobProgress(event.replacingOccurrences(of: "progress", with: "status")) == nil)
}

@Test func nodeConnections() throws {
    let data = try JSONSerialization.data(withJSONObject: fixture("workflow"))
    let flow = try Workflow(path: "demo.json", source: data, schemas: [:])
    #expect(flow.nodes.first?.outputs == ["2"])
    #expect(flow.nodes.last?.inputs == ["1"])
}

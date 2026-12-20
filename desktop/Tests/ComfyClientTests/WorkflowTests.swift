import Foundation
import Testing
@testable import ComfyClient

@Test(.enabled(if: ProcessInfo.processInfo.environment["FLOW_FIXTURES"] != nil))
func musicWorkflows() throws {
    let directory = URL(fileURLWithPath: try #require(ProcessInfo.processInfo.environment["FLOW_FIXTURES"]))
    var schemas: [String:Data] = [:]
    for file in try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil) where file.pathExtension == "json" {
        let name = file.deletingPathExtension().lastPathComponent
        if let schema = try? object(Data(contentsOf: file))[name] as? Object {
            schemas[name] = try JSONSerialization.data(withJSONObject: schema)
        }
    }
    for name in ["01","02"] {
        let data = try Data(contentsOf: directory.appending(path: name + ".json"))
        let workflow = try Workflow(path: name, source: data, schemas: schemas)
        let lyrics = try #require(workflow.fields.values.first { $0.ref.nodeId == "10" && $0.title.contains("가사") })
        #expect(lyrics.multiline)
        let request = try object(workflow.request([lyrics.id:"TEST-LYRICS"]))
        let prompt = try #require(request["prompt"] as? [String:Object])
        #expect(prompt.values.contains { ($0["inputs"] as? Object)?["value"] as? String == "TEST-LYRICS" })
        #expect(prompt["4"] != nil)
    }
}

@Test func workflowRoundTrip() throws {
    let source = Data(#"{"extra":{"linearMode":true,"comfyroid":{"preserved":42}},"nodes":[{"id":1,"type":"Example","inputs":[{"name":"prompt","widget":{}},{"name":"seed","widget":{}},{"name":"enabled","widget":{}}],"widgets_values":["a",10,"fixed",true]}]}"#.utf8)
    let schemas = ["Example":Data(#"{"output_node":true,"input":{"required":{"seed":["INT",{"min":1}],"enabled":["BOOLEAN",{}],"prompt":["STRING",{"multiline":true}]}}}"#.utf8)]
    let flow = try Workflow(path:"test.json",source:source,schemas:schemas)
    var layout = flow.layout
    layout.name = "Song"
    layout.sections[0].fields[0].label = "가사"
    layout.sections[0].fields[1].defaultValue = "25"
    layout.move(layout.sections[0].fields[1].id, to:nil)
    let saved = try flow.updated(layout)
    let extra = try #require(try object(saved)["extra"] as? Object)
    #expect(extra["linearMode"] as? Bool == true)
    #expect((extra["comfyroid"] as? Object)?["preserved"] as? Int == 42)
    let edited = try Workflow(path:flow.path,source:saved,schemas:schemas)
    #expect(edited.layout == layout)
    let ref = layout.sections[0].fields[0]
    let payload = try object(edited.request([ref.id:"runtime"]))
    let inputs = try #require((payload["prompt"] as? [String:Object])?["1"]?["inputs"] as? Object)
    #expect(inputs["seed"] as? Int == 25)
    #expect(inputs["prompt"] as? String == "runtime")
    #expect(inputs["enabled"] as? Bool == true)
    #expect(throws: FlowError.self) { try edited.request([layout.hidden[0].id:"0"]) }
    #expect(!String(decoding:saved,as:UTF8.self).contains("runtime"))
}

@Test(.enabled(if: ProcessInfo.processInfo.environment["COMFYROID_READ_ONLY_SERVER"] != nil))
func serverDryRun() async throws {
    let address = try #require(ProcessInfo.processInfo.environment["COMFYROID_READ_ONLY_SERVER"])
    let client = try ComfyClient(address)
    let rows = try await client.list(.workflow)
    let targets = rows.filter { $0.name.hasPrefix("01_") || $0.name.hasPrefix("02_") }
    #expect(!targets.isEmpty)
    for item in targets {
        let workflow = try await client.workflow(item.path)
        let request = try object(workflow.request([:]))
        let prompt = try #require(request["prompt"] as? Object)
        print(item.name.prefix(3), "fields", workflow.fields.count, "nodes", prompt.count, "missing", workflow.missing.count)
        #expect(!prompt.isEmpty)
    }
}

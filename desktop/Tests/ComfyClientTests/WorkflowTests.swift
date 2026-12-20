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

@Test func albumInputs() throws {
    let source = Data(#"{"nodes":[{"id":1,"type":"HanaMusicAlbum","inputs":[{"name":"songs","widget":{}},{"name":"cover_file","widget":{}}],"widgets_values":["",""]}]}"#.utf8)
    let schemas = ["HanaMusicAlbum":Data(#"{"output_node":true,"input":{"required":{"songs":["STRING",{"multiline":true}],"cover_file":["STRING",{}]}}}"#.utf8)]
    let flow = try Workflow(path: "album.json", source: source, schemas: schemas)
    let tracks = try #require(flow.fields.values.first { $0.albumAsset == .songs })
    let cover = try #require(flow.fields.values.first { $0.albumAsset == .cover })
    let song = Item(id: "a", name: "a.song", kind: .asset, path: "a.song")
    #expect(AlbumAsset.songs.directPath(song, from: .output) == "./a.song")
    #expect(AlbumAsset.songs.directPath(song, from: .input) == nil)
    #expect(AlbumAsset.songs.directPath(song, from: .archive) == nil)
    #expect(AlbumAsset.songs.key("a.song") == AlbumAsset.songs.key("music_prod_v11f/a.song"))
    #expect(!AlbumAsset.songs.accepts("a.flac"))
    #expect(AlbumAsset.cover.accepts("cover.WEBP"))
    #expect(!AlbumAsset.cover.accepts("cover.gif"))
    let order = "music_prod_v11f/b.song\n./a.song"
    let payload = try object(flow.request([tracks.id: order, cover.id: "art/cover.png"]))
    let inputs = try #require((payload["prompt"] as? [String:Object])?["1"]?["inputs"] as? Object)
    #expect(inputs["songs"] as? String == order)
    let archived = try object(flow.request([tracks.id: order], archiveAlbum: true))
    #expect((archived["prompt"] as? [String:Object])?["1"]?["class_type"] as? String == "ComfyroidAlbum")
    #expect((payload["prompt"] as? [String:Object])?["1"]?["class_type"] as? String == "HanaMusicAlbum")
    #expect(try object(flow.source)["nodes"] is [Object])
    #expect(inputs["cover_file"] as? String == "art/cover.png")
}

@Test(.enabled(if: ProcessInfo.processInfo.environment["COMFYROID_ALBUM_FIXTURE"] != nil))
func albumFixture() async throws {
    let port = try #require(ProcessInfo.processInfo.environment["COMFYROID_ALBUM_FIXTURE"].flatMap(UInt16.init))
    let client = try ComfyClient("http://127.0.0.1:\(port)")
    let name = "테스트 +.song"
    let url = client.assetURL(.output, name, "").appending(path: "lyrics")
    let (lyrics, _) = try await URLSession.shared.data(from: url)
    #expect(String(decoding: lyrics, as: UTF8.self) == "첫 줄\n둘째 줄")
    let output = try await client.list(.output)
    let song = try #require(output.first { $0.name == name })
    let destination = try await client.changeAsset(song, in: .output, change: .transfer)
    #expect(destination == "archive/output/" + name)
    let archive = try await client.list(.archive)
    let moved = try #require(archive.first { $0.name == name })
    let restored = try await client.changeAsset(moved, in: .archive, change: .transfer)
    #expect(restored == "output/" + name)
    let restoredFiles = try await client.list(.output)
    let file = try #require(restoredFiles.first { $0.name == name })
    _ = try await client.changeAsset(file, in: .output, change: .rename("renamed.song"))
    let renamed = try await client.list(.output)
    let changed = try #require(renamed.first { $0.name == "renamed.song" })
    _ = try await client.changeAsset(changed, in: .output, change: .delete)
    for source in [Library.output, .input, .archive] {
        for role in [AlbumAsset.cover, .songs] {
            let files = try await client.list(source)
            let file = try #require(files.first { role.accepts($0.name) && !$0.path.hasPrefix("ComfyroidAlbums/") })
            let path = try await client.albumPath(file, from: source, for: role)
            let targets = try await client.list(role.destination)
            #expect(targets.contains { role.directPath($0, from: role.destination) == path })
        }
    }
}

@Test func archiveAlbumNavigation() {
    let tracks = ["output/albums/여름/02.song", "output/albums/여름/01.song", "input/demo.song",
                  "output/albums/여름밤/03.song"].map { path in
        Item(id: path, name: (path as NSString).lastPathComponent, kind: .asset, path: path)
    }
    let root = Item.archiveContents(tracks, folder: "", searching: false)
    #expect(root.map(\.name) == ["여름", "demo.song", "여름밤"])
    #expect(root.first?.kind == .folder)
    #expect(Item.archiveContents(tracks, folder: "여름", searching: false).map(\.name) == ["01.song", "02.song"])
    #expect(Item.archiveContents(tracks, folder: "", searching: true).count == 4)
}

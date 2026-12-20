import AVKit
import ComfyClient
import SwiftUI
import UniformTypeIdentifiers

extension Item {
    var mediaType: UTType? {
        if subtitle == "SONG" { return .audio }
        return UTType(filenameExtension: subtitle.lowercased())
    }
    var symbol: String {
        switch kind {
        case .flow: return "point.3.connected.trianglepath.dotted"
        case .folder: return "folder.fill"
        case .job: return "list.bullet.rectangle"
        case .asset:
            if mediaType?.conforms(to: .audio) == true { return "music.note" }
            if mediaType?.conforms(to: .movie) == true { return "film" }
            if mediaType?.conforms(to: .image) == true { return "photo" }
            return "doc"
        }
    }
}

struct Inspector: View {
    let client: ComfyClient
    let item: Item
    @State private var graph: Graph?
    @State private var failure: String?


    var body: some View {
        VStack(spacing: 0) {
            if let url = item.preview {
                if item.mediaType?.conforms(to: .image) == true {
                    AsyncImage(url: url) { phase in
                        switch phase {
                        case .success(let image): image.resizable().scaledToFit()
                        case .failure: ContentUnavailableView("이미지를 열 수 없습니다", systemImage: "photo")
                        default: ProgressView()
                        }
                    }.frame(maxWidth: .infinity, maxHeight: .infinity).padding()
                } else if item.mediaType?.conforms(to: .audio) == true || item.mediaType?.conforms(to: .movie) == true {
                    MediaPreview(url: url, item: item)
                } else {
                    ContentUnavailableView(item.name, systemImage: item.symbol)
                }
            }
            Form {
                Section("세부 정보") {
                    LabeledContent("이름", value: item.name)
                    LabeledContent(item.kind == .job ? "작업 ID" : "경로", value: item.path)
                    if let date = item.modified { LabeledContent("수정일", value: date.formatted()) }
                    if let graph {
                        LabeledContent("노드", value: "\(graph.nodes.count)개")
                        LabeledContent("연결", value: "\(graph.links)개")
                    }
                }
                if let graph {
                    Section("워크플로우 노드") {
                        ForEach(graph.nodes.indices, id: \.self) { Text(graph.nodes[$0]) }
                    }
                } else if let failure {
                    Text(failure).foregroundStyle(.red)
                } else if item.kind == .flow {
                    ProgressView().controlSize(.small)
                }
            }.formStyle(.grouped).textSelection(.enabled)
                .frame(maxHeight: item.kind == .asset ? 210 : .infinity)
        }
        .toolbar {
            if let original = item.original {
                Link(destination: original) { Label("원본 열기", systemImage: "arrow.up.forward.app") }
            }
        }
        .task {
            guard item.kind == .flow else { return }
            do { graph = try await client.graph(item.path) }
            catch { failure = error.localizedDescription }
        }
    }
}

private struct MediaPreview: View {
    let url: URL
    let item: Item
    @State private var player: AVPlayer?
    @State private var artwork: NSImage?
    @State private var temporary: URL?
    @State private var failure: String?
    private var audio: Bool { item.mediaType?.conforms(to: .audio) == true }

    var body: some View {
        VStack {
            if let failure {
                ContentUnavailableView("미리보기 불가", systemImage: "exclamationmark.triangle",
                                       description: Text(failure))
            } else if let player {
                if audio {
                    if let artwork {
                        Image(nsImage: artwork).resizable().scaledToFit().padding()
                    } else {
                        Image(systemName: "music.note").font(.system(size: 64))
                            .foregroundStyle(.secondary).frame(maxHeight: .infinity)
                    }
                }
                PlayerView(player: player, audio: audio).frame(height: audio ? 54 : nil)
            } else { ProgressView("미디어 준비 중…") }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task(id: url) { await prepare() }
        .onDisappear { cleanup() }
    }

    private func cleanup() {
        player?.pause()
        player = nil
        artwork = nil
        if let temporary { try? FileManager.default.removeItem(at: temporary) }
        temporary = nil
    }

    private func prepare() async {
        failure = nil
        do {
            var asset = AVURLAsset(url: url)
            let canStream = item.subtitle == "SONG" ? false : (try? await asset.load(.isPlayable)) == true
            if !canStream {
                try Task.checkCancellation()
                let (file, response) = try await URLSession.shared.download(from: url)
                guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
                    throw ClientError.unexpected
                }
                try Task.checkCancellation()
                let ext = item.subtitle == "SONG" ? "flac" : item.subtitle.lowercased()
                let target = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
                    .appendingPathExtension(ext)
                try FileManager.default.moveItem(at: file, to: target)
                temporary = target
                asset = AVURLAsset(url: target)
                guard try await asset.load(.isPlayable) else { throw URLError(.cannotDecodeContentData) }
            }
            try Task.checkCancellation()
            player = AVPlayer(playerItem: AVPlayerItem(asset: asset))
            if audio, let tags = try? await asset.load(.commonMetadata),
               let cover = tags.first(where: { $0.commonKey == .commonKeyArtwork }),
               let data = try? await cover.load(.dataValue), !Task.isCancelled {
                artwork = NSImage(data: data)
            }
        } catch {
            cleanup()
            if !Task.isCancelled { failure = error.localizedDescription }
        }
    }
}

private struct PlayerView: NSViewRepresentable {
    let player: AVPlayer?
    let audio: Bool
    func makeNSView(context: Context) -> AVPlayerView {
        let view = AVPlayerView()
        view.controlsStyle = audio ? .floating : .inline
        return view
    }
    func updateNSView(_ view: AVPlayerView, context: Context) { view.player = player }
}

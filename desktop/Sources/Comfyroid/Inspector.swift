import AppKit
import AVKit
import ComfyClient
import SwiftUI
import UniformTypeIdentifiers

extension Item {
    var ext: String { (name as NSString).pathExtension.lowercased() }
    var mediaType: UTType? {
        if ["song", "flac", "opus", "ogg"].contains(ext) { return .audio }
        if ["mkv","webm","mp4","m4v","mov"].contains(ext) { return .movie }
        return UTType(filenameExtension: ext)
    }
    var isAudio: Bool { mediaType?.conforms(to: .audio) == true }
    var isMovie: Bool { mediaType?.conforms(to: .movie) == true }
    var isMesh: Bool { ["obj","stl","ply","glb","gltf","usdz","dae"].contains(ext) }
    var isText: Bool {
        mediaType?.conforms(to: .text) == true || ["txt","md","lrc","abc","log","json","yaml","yml","xml","csv","srt","vtt","ass","tsv"].contains(ext)
    }
    var symbol: String {
        switch kind {
        case .flow: return "point.3.connected.trianglepath.dotted"
        case .folder: return "folder.fill"
        case .job: return "list.bullet.rectangle"
        case .asset:
            if isAudio { return "music.note" }
            if isMovie { return "film" }
            if isMesh { return "cube" }
            if mediaType?.conforms(to: .image) == true { return "photo" }
            return isText ? "doc.text" : "doc"
        }
    }
}

struct Inspector: View {
    let client: ComfyClient
    let item: Item
    let progress: JobProgress?
    @State private var info = false
    @State private var saving = false
    @State private var failure: String?
    @State private var retry = 0

    var body: some View {
        if let url = item.preview {
            VStack(spacing: 0) {
                HStack(spacing: 12) {
                    SymbolTile(symbol: item.symbol, tint: item.isAudio ? .pink : .blue)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(item.name).font(.headline).lineLimit(1).truncationMode(.middle)
                        Text(item.subtitle).font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    if saving { ProgressView().controlSize(.small) }
                    Button { info.toggle() } label: { Label("정보", systemImage: "info.circle") }
                        .popover(isPresented: $info) { metadata.frame(width: 330).padding(18) }
                    Button(action: download) { Label("원본 저장", systemImage: "square.and.arrow.down") }
                        .disabled(saving).keyboardShortcut("s")
                }.labelStyle(.iconOnly).controlSize(.large).padding(16)
                Divider()
                if let failure { Notice(message: failure).padding() }
                PreviewSurface(url: url, item: item, retry: { retry += 1 })
                    .id(retry).frame(maxWidth: .infinity,maxHeight: .infinity)
            }
        } else { metadata.padding(24) }
    }

    private var metadata: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(item.name).font(.headline)
            Divider()
            LabeledContent(item.kind == .job ? "작업 ID" : "경로", value: item.path)
            LabeledContent(item.kind == .job ? "상태" : "형식", value: item.subtitle)
            if item.kind == .job, let progress, progress.id == item.id {
                ProgressView(value: progress.value, total: progress.max)
                Text("노드 #\(progress.node) · \(progress.value.formatted()) / \(progress.max.formatted())")
            }
            if let date = item.modified { LabeledContent("수정일", value: date.formatted()) }
        }.textSelection(.enabled)
    }

    private func download() {
        guard let url = item.original else { return }
        let panel = NSSavePanel()
        panel.nameFieldStringValue = (item.name as NSString).lastPathComponent
        guard panel.runModal() == .OK, let target = panel.url else { return }
        saving = true; failure = nil
        Task {
            defer { saving = false }
            do {
                let (source, response) = try await URLSession.shared.download(from: url)
                guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw ClientError.unexpected }
                if FileManager.default.fileExists(atPath: target.path) {
                    _ = try FileManager.default.replaceItemAt(target, withItemAt: source)
                } else { try FileManager.default.moveItem(at: source, to: target) }
            } catch { self.failure = error.localizedDescription }
        }
    }
}

private struct PreviewSurface: View {
    let url: URL
    let item: Item
    let retry: () -> Void
    @State private var player: AVPlayer?
    @State private var lyrics = ""
    @State private var showLyrics = true
    @State private var artwork: NSImage?
    @State private var text: String?
    @State private var local: URL?
    @State private var failure: String?
    @State private var title = ""
    @State private var artist = ""
    @State private var zoom = 1.0
    @State private var baseZoom = 1.0

    var body: some View {
        ZStack {
            if let failure {
                ContentUnavailableView {
                    Label("미리보기 불가", systemImage: "exclamationmark.triangle")
                } description: { Text(failure) } actions: { Button("다시 시도", action: retry) }
            } else if let player {
                if item.isAudio { audio(player) }
                else { magnified { PlayerView(player: player) } }
            } else if let artwork {
                magnified { Image(nsImage: artwork).resizable().scaledToFit() }
            } else if let text {
                TextView(content: text)
            } else if item.isMesh, let local {
                MeshPreview(url: local)
            } else {
                ProgressView("미리보기 준비 중…")
            }
        }
        .task(id: url) { await prepare() }
        .task(id: url) {
            guard item.ext == "song" else { return }
            let endpoint = url.appending(path: "lyrics")
            guard let (bytes, response) = try? await URLSession.shared.bytes(from: endpoint),
                  (response as? HTTPURLResponse)?.statusCode == 200, response.mimeType == "text/plain" else { return }
            var data = Data()
            do {
                for try await byte in bytes {
                    guard data.count < 256 * 1024 else { return }
                    data.append(byte)
                }
                try Task.checkCancellation()
                lyrics = String(data: data, encoding: .utf8) ?? ""
            } catch { return }
        }
        .onDisappear { cleanup() }
    }

    private func audio(_ player: AVPlayer) -> some View {
        VStack(spacing: 16) {
            Spacer(minLength: 0)
            if !lyrics.isEmpty && showLyrics {
                ScrollView {
                    Text(lyrics).textSelection(.enabled).font(.title3).lineSpacing(5)
                        .frame(maxWidth: .infinity).padding()
                }.frame(maxWidth: 520)
            } else if let artwork {
                Image(nsImage: artwork).resizable().aspectRatio(contentMode: .fit)
                    .clipShape(RoundedRectangle(cornerRadius: 18))
                    .shadow(color: .black.opacity(0.16), radius: 20, y: 8)
                    .frame(maxWidth: 360, maxHeight: 360)
            } else {
                SymbolTile(symbol: "waveform", tint: .pink, size: 140)
            }
            VStack(spacing: 5) {
                Text(title.isEmpty ? (item.name as NSString).deletingPathExtension : title)
                    .font(.title2.bold()).lineLimit(2)
                if !artist.isEmpty { Text(artist).foregroundStyle(.secondary) }
            }
            if !lyrics.isEmpty {
                Picker("보기", selection: $showLyrics) {
                    Text("커버").tag(false)
                    Text("가사").tag(true)
                }.labelsHidden().pickerStyle(.segmented).frame(width: 150)
            }
            AudioControls(player: player)
                .frame(maxWidth: 480).fixedSize(horizontal: false, vertical: true)
                .layoutPriority(1)
            Spacer(minLength: 0)
        }.padding(32).frame(maxWidth: .infinity,maxHeight: .infinity)
        .background {
            if let artwork {
                GeometryReader { geo in
                    Image(nsImage: artwork).resizable().scaledToFill()
                        .frame(width: geo.size.width,height: geo.size.height).blur(radius: 80).opacity(0.26)
                }.clipped()
            }
        }
    }

    private func magnified<Content: View>(@ViewBuilder content: @escaping () -> Content) -> some View {
        VStack(spacing: 0) {
            GeometryReader { geo in
                ScrollView([.horizontal,.vertical]) {
                    content().frame(width: geo.size.width * zoom, height: geo.size.height * zoom)
                }
                .simultaneousGesture(MagnifyGesture().onChanged { value in
                    zoom = min(6, max(1, baseZoom * value.magnification))
                }.onEnded { _ in baseZoom = zoom })
            }
            HStack {
                Button { setZoom(zoom / 1.25) } label: { Image(systemName:"minus.magnifyingglass") }.disabled(zoom <= 1)
                Button("\(Int(zoom * 100))%") { setZoom(1) }.monospacedDigit().help("화면에 맞춤")
                Button { setZoom(zoom * 1.25) } label: { Image(systemName:"plus.magnifyingglass") }.disabled(zoom >= 6)
            }.buttonStyle(.borderless).padding(12)
        }
    }

    private func setZoom(_ value: Double) {
        zoom = min(6, max(1, value)); baseZoom = zoom
    }

    private func cleanup() {
        player?.pause()
        player = nil
        if let local { try? FileManager.default.removeItem(at: local) }
        local = nil
    }

    // Keep AVMetadataItem off the main actor on SDKs where it is not Sendable.
    private nonisolated static func audioMetadata(at url: URL) async -> (artwork: Data?, title: String, artist: String) {
        let asset = AVURLAsset(url: url)
        var artwork: Data?
        var title = ""
        var artist = ""
        for tag in (try? await asset.load(.commonMetadata)) ?? [] {
            switch tag.commonKey {
            case .commonKeyArtwork: artwork = try? await tag.load(.dataValue)
            case .commonKeyTitle: title = (try? await tag.load(.stringValue)) ?? ""
            case .commonKeyArtist: artist = (try? await tag.load(.stringValue)) ?? ""
            default: break
            }
        }
        return (artwork, title, artist)
    }

    private func prepare() async {
        do {
            if !item.isMesh && item.isText {
                var request = URLRequest(url: url)
                request.setValue("bytes=0-2097152", forHTTPHeaderField: "Range")
                let (data, response) = try await URLSession.shared.data(for: request)
                guard let status = response as? HTTPURLResponse, (200...299).contains(status.statusCode) else { throw ClientError.unexpected }
                text = String(decoding: data.prefix(2097152), as: UTF8.self) + (data.count > 2097152 ? "\n… (2 MiB 미리보기)" : "")
                return
            }
            let (file, response) = try await URLSession.shared.download(from: url)
            guard let http = response as? HTTPURLResponse, http.statusCode == 200 else { throw ClientError.unexpected }
            try Task.checkCancellation()
            let ext = item.ext == "song" ? "flac" : item.ext
            let target = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
                .appendingPathExtension(ext)
            try FileManager.default.moveItem(at: file, to: target)
            local = target
            if item.isMesh { return }
            if !item.isAudio && !item.isMovie {
                guard let image = NSImage(contentsOf: target) else { throw URLError(.cannotDecodeContentData) }
                artwork = image
                return
            }
            let asset = AVURLAsset(url: target)
            guard try await asset.load(.isPlayable) else { throw URLError(.cannotDecodeContentData) }
            try Task.checkCancellation()
            let track = AVPlayerItem(asset: asset)
            player = AVPlayer(playerItem: track)
            if item.isAudio {
                let metadata = await Self.audioMetadata(at: target)
                try Task.checkCancellation()
                artwork = metadata.artwork.flatMap { NSImage(data: $0) }
                title = metadata.title
                artist = metadata.artist
            }
            let failures = NotificationCenter.default.notifications(
                named: .AVPlayerItemFailedToPlayToEndTime, object: track
            ).map { _ in () }
            for await _ in failures {
                if Task.isCancelled { return }
                throw URLError(.cannotDecodeContentData)
            }
        } catch {
            cleanup()
            if !Task.isCancelled { failure = error.localizedDescription }
        }
    }
}

private struct AudioControls: View {
    let player: AVPlayer
    @State private var scrub: Double?
    @State private var volume: Float = 1

    var body: some View {
        TimelineView(.periodic(from: .now, by: 0.25)) { _ in
            let length = player.currentItem?.duration.seconds ?? 0
            let duration = length.isFinite ? max(0, length) : 0
            let elapsed = player.currentTime().seconds
            let position = min(duration, max(0, elapsed.isFinite ? elapsed : 0))
            let playing = player.timeControlStatus != .paused
            VStack(spacing: 10) {
                HStack(spacing: 10) {
                    Text(clock(scrub ?? position))
                    Slider(value: Binding(get: { scrub ?? position }, set: { scrub = $0 }),
                           in: 0...max(duration, 0.001)) { editing in
                        if !editing, let scrub {
                            seek(scrub)
                            self.scrub = nil
                        }
                    }
                    .accessibilityLabel("재생 위치")
                    .disabled(duration == 0)
                    Text(clock(duration))
                }.font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                HStack(spacing: 16) {
                    Button("10초 뒤로", systemImage: "gobackward.10") { seek(max(0, position - 10)) }
                    Button(playing ? "일시 정지" : "재생", systemImage: playing ? "pause.fill" : "play.fill") {
                        if playing { player.pause() }
                        else {
                            if duration > 0 && position >= duration { seek(0) }
                            player.play()
                        }
                    }.font(.title2).frame(width: 28)
                    Button("10초 앞으로", systemImage: "goforward.10") { seek(min(duration, position + 10)) }
                    Spacer(minLength: 0)
                    Image(systemName: volume == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill")
                        .font(.body).frame(width: 18)
                    Slider(value: $volume, in: 0...1)
                        .frame(maxWidth: 92).accessibilityLabel("음량")
                        .onChange(of: volume) { player.volume = volume }
                }.font(.title3).buttonStyle(.plain).labelStyle(.iconOnly)
            }.padding(16).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
        }
    }

    private func seek(_ seconds: Double) {
        player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600))
    }

    private func clock(_ seconds: Double) -> String {
        let total = Int(seconds)
        return String(format: "%d:%02d", total / 60, total % 60)
    }
}

private struct PlayerView: NSViewRepresentable {
    let player: AVPlayer
    func makeNSView(context: Context) -> AVPlayerView {
        let view = AVPlayerView()
        view.controlsStyle = .inline
        view.showsFullScreenToggleButton = true
        view.player = player
        return view
    }
    func updateNSView(_ view: AVPlayerView, context: Context) { view.player = player }
}

private struct TextView: NSViewRepresentable {
    let content: String
    func makeNSView(context: Context) -> NSScrollView {
        let view = NSTextView.scrollableTextView()
        if let text = view.documentView as? NSTextView {
            text.isEditable = false
            text.isSelectable = true
            text.textContainerInset = NSSize(width: 20, height: 20)
            text.font = .monospacedSystemFont(ofSize: 14, weight: .regular)
            text.string = content
        }
        return view
    }
    func updateNSView(_ view: NSScrollView, context: Context) {}
}

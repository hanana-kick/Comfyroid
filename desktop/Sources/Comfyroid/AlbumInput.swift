import ComfyClient
import SwiftUI

struct AlbumInput: View {
    let client: ComfyClient
    let role: AlbumAsset
    let title: String
    @Binding var value: String
    @State private var showingPicker = false
    @State private var manual = false
    @Binding var uploading: Bool

    private var paths: [String] {
        value.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            HStack {
                Text(title == role.rawValue ? (role == .songs ? "수록곡" : "앨범 커버") : title)
                    .fontWeight(.medium)
                Spacer()
                Button { showingPicker = false; manual.toggle() } label: {
                    Image(systemName: manual ? "list.bullet" : "pencil")
                }.help(manual ? "목록으로 보기" : "경로 직접 입력")
                Button(role == .songs ? "곡 선택" : "커버 선택",
                       systemImage: role == .songs ? "music.note.list" : "photo") { showingPicker.toggle() }
            }
            .disabled(uploading)
            if showingPicker {
                AlbumPicker(client: client, role: role, existing: paths, busy: $uploading, showing: $showingPicker) {
                    value = $0.joined(separator: "\n")
                    manual = false
                }
            } else if manual {
                if role == .songs {
                    TextEditor(text: $value).frame(height: 110)
                    Text("수록 순서대로 한 줄에 한 곡씩 입력하세요.").font(.caption).foregroundStyle(.secondary)
                } else {
                    TextField("input 폴더 기준 경로", text: $value).textFieldStyle(.roundedBorder)
                }
            } else {
                let entries = paths
                ForEach(Array(entries.enumerated()), id: \.offset) { index, path in
                    HStack {
                        if role == .songs {
                            Text(String(index + 1)).monospacedDigit().foregroundStyle(.secondary)
                        } else {
                            CoverTile(url: client.assetURL(.input, (path as NSString).lastPathComponent,
                                                           (path as NSString).deletingLastPathComponent))
                        }
                        Text((path as NSString).lastPathComponent).lineLimit(1).truncationMode(.middle).help(path)
                        Spacer()
                        if role == .songs {
                            Button("위로", systemImage: "chevron.up") { move(entries, index, index - 1) }
                                .disabled(index == 0)
                            Button("아래로", systemImage: "chevron.down") { move(entries, index, index + 1) }
                                .disabled(index == entries.count - 1)
                        }
                        Button("선택 해제", systemImage: "xmark.circle") {
                            var remaining = entries
                            remaining.remove(at: index)
                            value = remaining.joined(separator: "\n")
                        }
                    }.buttonStyle(.borderless).labelStyle(.iconOnly)
                }
            }
        }
    }

    private func move(_ entries: [String], _ source: Int, _ target: Int) {
        var result = entries
        result.swapAt(source, target)
        value = result.joined(separator: "\n")
    }
}

private struct CoverTile: View {
    let url: URL?
    var body: some View {
        AsyncImage(url: url) { image in image.resizable().scaledToFill() }
            placeholder: { SymbolTile(symbol: "photo", tint: .blue, size: 40) }
            .frame(width: 40, height: 40).clipShape(RoundedRectangle(cornerRadius: 7))
    }
}

private struct Pick {
    let item: Item
    let source: Library
}

private struct AlbumPicker: View {
    let client: ComfyClient
    let role: AlbumAsset
    let existing: [String]
    @Binding var busy: Bool
    @Binding var showing: Bool
    let apply: ([String]) -> Void

    @State private var source: Library = .output
    @State private var rows: [Item] = []
    @State private var picked: [Pick] = []
    @State private var search = ""
    @State private var loading = true
    @State private var failure: String?
    @State private var revision = 0

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(role == .songs ? "수록곡 추가" : "앨범 커버 선택").font(.headline)
                Spacer()
                Button("새로고침", systemImage: "arrow.clockwise") { revision += 1 }.labelStyle(.iconOnly)
            }
            Picker("저장 위치", selection: $source) {
                ForEach([Library.output, .input, .archive]) { library in
                    Text(library.title).tag(library)
                }
            }.pickerStyle(.segmented).labelsHidden()
            TextField("파일 이름 또는 폴더 검색", text: $search).textFieldStyle(.roundedBorder)
            let matches = rows.filter { search.isEmpty || $0.path.localizedCaseInsensitiveContains(search) }
            Group {
                if loading { ProgressView() }
                else if matches.isEmpty {
                    Text(search.isEmpty ? "선택 가능한 파일 없음 · " + (role == .songs ? ".song" : "PNG, JPG, WebP") : "검색 결과 없음").foregroundStyle(.secondary)
                } else {
                    ScrollView { LazyVStack(spacing: 2) { ForEach(matches) { item in row(item) } } }
                }
            }.frame(maxWidth: .infinity, maxHeight: .infinity)
            if let failure { Notice(message: failure) }
            if picked.contains(where: { role.directPath($0.item, from: $0.source) == nil }) {
                Text("확인하면 필요한 파일을 \(role.destination.title) 폴더로 복사합니다. 원본은 유지됩니다.")
                    .font(.callout).foregroundStyle(.secondary)
            }
            HStack {

                Spacer()
                Button("취소") { if !busy { showing = false } }
                Button(role == .songs ? "\(picked.count)곡 추가" : "선택") { confirm() }
                    .buttonStyle(.borderedProminent).disabled(picked.isEmpty || busy)
            }
        }
        .padding(12).frame(height: 344).background(.quaternary.opacity(0.4), in: RoundedRectangle(cornerRadius: 10))
        .allowsHitTesting(!busy)
        .overlay {
            if busy { ProgressView().padding().background(.regularMaterial, in: RoundedRectangle(cornerRadius: 10)) }
        }
        .task(id: "\(source.rawValue)-\(revision)") {
            loading = true
            failure = nil
            rows = []
            do {
                let result = try await client.list(source)
                try Task.checkCancellation()
                rows = result.filter { role.accepts($0.name) }
            } catch {
                if Task.isCancelled { return }
                failure = error.localizedDescription
            }
            loading = false
        }
        .onChange(of: source) { search = "" }
    }

    private func row(_ item: Item) -> some View {
        let index = picked.firstIndex { $0.source == source && $0.item.id == item.id }
        let direct = role.directPath(item, from: source)
        let added = role == .songs && direct.map { existing.map(role.key).contains(role.key($0)) } == true
        return Button {
            if let index { picked.remove(at: index) }
            else {
                if role == .cover { picked.removeAll() }
                picked.append(Pick(item: item, source: source))
            }
        } label: {
            HStack(spacing: 10) {
                if role == .cover { CoverTile(url: item.preview) }
                else { SymbolTile(symbol: "music.note", tint: .pink, size: 40) }
                VStack(alignment: .leading, spacing: 3) {
                    Text(item.name).lineLimit(1).truncationMode(.middle)
                    if item.path != item.name {
                        Text((item.path as NSString).deletingLastPathComponent)
                            .font(.caption).foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle)
                    }
                }
                Spacer()
                if added { Text("추가됨").foregroundStyle(.secondary) }
                else if let index {
                    Image(systemName: role == .songs && index < 50 ? "\(index + 1).circle.fill" : "checkmark.circle.fill")
                        .foregroundStyle(Color.accentColor)
                } else { Image(systemName: "circle").foregroundStyle(.tertiary) }
            }.font(.body).padding(.vertical, 4).contentShape(Rectangle())
        }.buttonStyle(.plain).disabled(added)
    }

    private func confirm() {
        guard !busy else { return }
        let direct = picked.compactMap { role.directPath($0.item, from: $0.source) }
        if direct.count == picked.count {
            apply(role == .songs ? existing + direct : direct)
            showing = false
            return
        }
        busy = true
        failure = nil
        Task {
            defer { busy = false }
            do {
                var result = role == .songs ? existing : []
                for pick in picked {
                    let path = try await client.albumPath(pick.item, from: pick.source, for: role)
                    if !result.map(role.key).contains(role.key(path)) { result.append(path) }
                }
                apply(result)
                showing = false
            } catch { failure = error.localizedDescription }
        }
    }
}

import SwiftUI
import ComfyClient
import UniformTypeIdentifiers

enum LibraryAction: String, Identifiable {
    case folder = "새 폴더", load = "JSON 가져오기", export = "JSON 내보내기"
    case move = "이동 및 이름 변경", unregister = "앱 등록 해제", delete = "서버에서 삭제"
    case edit = "이름 및 메모", archive = "보관", restore = "복원", clear = "전체 삭제"
    var id: String { rawValue }
    var destructive: Bool { [.delete, .clear, .unregister].contains(self) }
}

extension ComfyClient {
    func noteKey(_ path: String) -> String { "note/" + base.absoluteString + "/" + path }
}

struct LibraryActions: View {
    let library: Library
    let files: [Item]
    let rows: [Item]
    let allowClear: Bool
    let perform: (LibraryAction) -> Void

    var body: some View {
        if library.isFlow {
            action(.folder)
            action(.load)
            if !files.isEmpty && files.allSatisfy({ $0.kind == .flow }) {
                Divider()
                if files.count == 1 { action(.export) }
                action(.move)
                action(library == .app ? .unregister : .delete)
            }
        } else {
            if let file = files.first, files.count == 1, file.kind == .asset {
                action(.edit)
                if file.canRemove && file.version != nil {
                    action(library == .archive ? .restore : .archive)
                    action(.delete)
                }
            }
            if allowClear, [.input, .output].contains(library), let file = rows.first,
               file.canRemove, file.snapshot != nil {
                Divider()
                action(.clear)
            }
        }
    }

    private func action(_ op: LibraryAction) -> some View {
        Button(op.rawValue + "…", role: op.destructive ? .destructive : nil) { perform(op) }
    }
}

struct LibrarySheet: View {
    let client: ComfyClient
    let library: Library
    let folder: String
    let files: [Item]
    let action: LibraryAction
    let refresh: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var note = ""
    @State private var error: String?
    @State private var busy = false
    @State private var completed = 0
    @State private var local: URL?
    private var prefix: String { folder.isEmpty ? "" : folder + "/" }
    private var canRename: Bool {
        library != .input && files.first?.canRemove == true && files.first?.version != nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(library.title + " · " + action.rawValue).font(.headline)
            if action == .clear {
                Text("모든 하위 폴더를 포함해 서버의 애셋 \(files.count)개를 영구 삭제합니다. 되돌릴 수 없습니다.")
                TextField("확인하려면 ‘전체 삭제’ 입력", text: $name)
            } else if action == .load || action == .folder {
                Text("위치  /" + folder).foregroundStyle(.secondary)
                if action == .load { Button(local?.lastPathComponent ?? "JSON 선택…") { chooseFile() } }
                TextField(action == .folder ? "폴더 이름" : "파일 이름", text: $name)
            } else {
                ScrollView {
                    VStack(alignment: .leading) {
                        ForEach(files) { file in Text(file.path).textSelection(.enabled) }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }.frame(height: min(110, CGFloat(files.count) * 24))
                switch action {
                case .move:
                    Text(files.count == 1 ? "서버 루트 기준 새 경로와 파일 이름" : "대상 폴더 경로 (루트는 빈칸)")
                    TextField("폴더/파일.json", text: $name)
                case .edit:
                    if canRename { TextField("파일 이름", text: $name) }
                    TextField("이 Mac에 저장할 메모", text: $note, axis: .vertical).lineLimit(2...6)
                case .unregister: Text("앱 화면 설정을 제거합니다. 서버의 워크플로우 파일은 유지됩니다.")
                case .delete: Text("서버 원본을 영구 삭제합니다. 되돌릴 수 없습니다.")
                default: EmptyView()
                }
            }
            if let error { Text(error).foregroundStyle(.red).textSelection(.enabled) }
            HStack {
                if busy { ProgressView().controlSize(.small) }
                Spacer()
                Button("닫기") { dismiss() }.keyboardShortcut(.cancelAction)
                Button(action.rawValue, role: action.destructive ? .destructive : nil) {
                    Task { await apply() }
                }.disabled((action == .clear && name != action.rawValue) || (action == .load && local == nil) || completed > 0)
            }
        }
        .textFieldStyle(.roundedBorder).disabled(busy).interactiveDismissDisabled(busy)
        .padding(22).frame(width: 440)
        .onAppear {
            guard let file = files.first else { return }
            name = action == .move ? (files.count == 1 ? file.path : folder) : (action == .edit ? file.name : "")
            note = UserDefaults.standard.string(forKey: key(file)) ?? ""
        }
        .onDisappear { if completed > 0 { refresh() } }
    }

    private func key(_ file: Item) -> String { client.noteKey(library.rawValue + "/" + file.path) }

    private func chooseFile() {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.json]
        if panel.runModal() == .OK, let url = panel.url { local = url; name = url.lastPathComponent }
    }

    private func apply() async {
        busy = true
        defer { busy = false }
        let defaults = UserDefaults.standard
        do {
            let filename = name.lowercased().hasSuffix(".json") ? name : name + ".json"
            switch action {
            case .folder, .load:
                guard !name.isEmpty, !name.contains("/"), !name.hasPrefix(".") else { throw ClientError.invalidAddress }
                if let local {
                    try await client.importWorkflow(local, path: prefix + filename, register: library == .app)
                } else { try await client.createFolder(prefix + name) }
                completed = 1
            case .clear:
                try await client.clearAssets(files, in: library)
                for file in files { defaults.removeObject(forKey: key(file)) }
                completed = files.count
            case .export:
                guard let file = files.first else { return }
                let panel = NSSavePanel()
                panel.allowedContentTypes = [.json]
                panel.nameFieldStringValue = (file.path as NSString).lastPathComponent
                guard panel.runModal() == .OK, let url = panel.url else { return }
                try await client.exportWorkflow(file.path, to: url)
            default:
                for file in files {
                    if file.kind == .flow {
                        switch action {
                        case .move:
                            let target = files.count == 1 ? filename :
                                (name.isEmpty ? "" : name + "/") + (file.path as NSString).lastPathComponent
                            guard !name.isEmpty || files.count > 1 else { throw ClientError.invalidAddress }
                            try await client.moveWorkflow(file.path, to: target)
                        case .unregister: try await client.unregister(file.path)
                        case .delete: try await client.deleteWorkflow(file.path)
                        default: throw ClientError.unexpected
                        }
                    } else if action == .edit && (!canRename || name == file.name) {
                        defaults.set(note, forKey: key(file))
                        dismiss()
                        return
                    } else {
                        let change: AssetChange = action == .edit ? .rename(name) : action == .delete ? .delete : .transfer
                        let destination = try await client.changeAsset(file, in: library, change: change)
                        defaults.removeObject(forKey: key(file))
                        if let destination { defaults.set(note, forKey: client.noteKey(destination)) }
                    }
                    completed += 1
                }
            }
            dismiss()
        } catch {
            self.error = (completed > 0 ? "\(completed)개 처리 후 중단 · " : "") + error.localizedDescription
        }
    }
}

import AppKit
import SwiftUI
import UniformTypeIdentifiers
import ComfyClient

@main
struct ComfyroidApp: App {
    var body: some Scene {
        WindowGroup("Comfyroid") {
            Workspace()
                .frame(minWidth: 980, minHeight: 580)
        }
        .defaultSize(width: 1250, height: 800)
        .commands { SidebarCommands() }
    }
}

extension Library {
    var title: String {
        switch self {
        case .app: "앱 플로우"
        case .workflow: "서버 플로우"
        case .queue: "실행 큐"
        case .output: "생성됨"
        case .input: "가져옴"
        case .archive: "보관"
        }
    }
    var accent: Color {
        switch self {
        case .app: .teal
        case .workflow: .indigo
        case .queue: .orange
        case .output: .blue
        case .input: .mint
        case .archive: .brown
        }
    }
    var symbol: String {
        switch self {
        case .app: "square.grid.2x2"
        case .workflow: "point.3.connected.trianglepath.dotted"
        case .queue: "list.bullet.rectangle"
        case .output: "photo.on.rectangle.angled"
        case .input: "tray.and.arrow.down"
        case .archive: "archivebox"
        }
    }
}

struct Workspace: View {
    @State private var clientID = UUID().uuidString
    @State private var live = false
    @State private var progress: JobProgress?
    @State private var queueCount = 0
    @State private var queueRevision = 0
    @State private var servers = UserDefaults.standard.stringArray(forKey: "servers") ?? []
    @State private var server: String?
    @State private var editingServer: String?
    @State private var filter = MediaFilter.all
    @State private var connecting = false
    @State private var page: Library? = .app
    @State private var folder = ""
    @State private var selection = Set<String>()
    @State private var operation: LibraryAction?
    @State private var targets: [Item] = []
    private var selected: String? { selection.count == 1 ? selection.first : nil }
    private var chosen: [Item] { results.filter { selection.contains($0.id) } }

    private func actions(_ files: [Item], toolbar: Bool = false) -> some View {
        LibraryActions(library: current, files: files, rows: rows, allowClear: toolbar && search.isEmpty && filter == .all) { action in
            targets = action == .clear ? rows : files
            operation = action
        }
    }
    @State private var search = ""
    @State private var revision = 0
    @State private var rows: [Item] = []
    @State private var loading = false
    @State private var failure: String?

    private var client: ComfyClient? { server.flatMap { try? ComfyClient($0, clientID: clientID) } }
    private var current: Library { page ?? .app }
    private var results: [Item] {
        let items = current == .archive ? Item.archiveContents(rows, folder: folder, searching: !search.isEmpty || filter != .all) : rows
        let visible = filter == .all ? items : items.filter { MediaFilter.kind($0) == filter }
        return search.isEmpty ? visible : visible.filter {
            $0.path.localizedCaseInsensitiveContains(search) || $0.name.localizedCaseInsensitiveContains(search) || $0.subtitle.localizedCaseInsensitiveContains(search)
        }
    }

    var body: some View {
        NavigationSplitView {
            List(selection: $page) {
                HStack(spacing: 9) {
                    Image(nsImage: NSApplication.shared.applicationIconImage).resizable().frame(width: 36, height: 36)
                    Text("Comfyroid").font(.title3.bold())
                }.padding(.vertical, 10)
                Section("워크플로우") { shortcuts([.app, .workflow, .queue]) }
                Section("애셋") { shortcuts([.output, .input, .archive]) }
            }
            .listStyle(.sidebar)
            .environment(\.defaultMinListRowHeight, 34)
            .navigationSplitViewColumnWidth(min: 168, ideal: 188, max: 236)
            .safeAreaInset(edge: .bottom) {
                HStack(spacing: 0) {
                    Menu {
                        ForEach(servers, id: \.self) { url in
                            let name = ServerProfile(url).name
                            Button(name.isEmpty ? url : name + " · " + url) { changeServer(url) }
                            .contextMenu { Button("목록에서 제거") { forget(url) } }
                        }
                        Divider()
                        Button("서버 추가…", systemImage: "plus") { connecting = true }
                        if let server {
                            Button("현재 서버 편집…", systemImage: "pencil") { editingServer = server; connecting = true }
                            Button("현재 서버 제거", systemImage: "minus.circle") { forget(server) }
                        }
                    } label: {
                        let profile = ServerProfile(server)
                        Label {
                            Text(profile.name.isEmpty ? client?.base.host ?? "서버 연결" : profile.name).lineLimit(1)
                        } icon: { profile.icon(20) }
                    }
                    .help(server ?? "서버 연결").padding(10)
                    if server != nil {
                        Circle().fill(live ? Color.green : Color.orange).frame(width: 7, height: 7)
                            .help(live ? "실시간 연결됨" : "실시간 연결 대기 중").padding(.trailing, 8)
                    }
                }
            }
        } content: {
            listing
                .background(Color(nsColor: .windowBackgroundColor).ignoresSafeArea(edges: .top))
                .overlay(alignment: .top) { Divider() }
                .navigationTitle(folder.isEmpty ? current.title : (folder as NSString).lastPathComponent)
                .navigationSubtitle(server == nil ? "" : "\(results.count)개")
                .navigationSplitViewColumnWidth(min: 200, ideal: 276, max: 380)
                .searchable(text: $search, placement: .toolbar, prompt: "이름, 형식")
                .toolbar {
                    if !folder.isEmpty {
                        Button("상위 폴더", systemImage: "chevron.left") {
                            folder = (folder as NSString).deletingLastPathComponent
                            search = ""
                        }.keyboardShortcut("[")
                    }
                    if client != nil && !current.isFlow && current != .queue {
                        Menu {
                            Picker("종류", selection: $filter) {
                                ForEach(MediaFilter.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                            }
                        } label: {
                            Label(filter.rawValue, systemImage: filter == .all ? "line.3.horizontal.decrease.circle" : "line.3.horizontal.decrease.circle.fill")
                        }.help("애셋 종류 · " + filter.rawValue)
                    }
                    if client != nil && current != .queue {
                        Menu("관리", systemImage: "ellipsis.circle") { actions(chosen, toolbar: true) }
                    }
                    Button("새로고침", systemImage: "arrow.clockwise") { revision += 1 }
                        .disabled(client == nil).keyboardShortcut("r")
                    Button("서버 추가", systemImage: "plus") { connecting = true }
                        .keyboardShortcut("k")
                }
        } detail: {
            if let client, let row = results.first(where: { $0.id == selected }) {
                Group {
                    if row.kind == .flow {
                        FlowPane(client: client, item: row, saved: { name in
                            if current == .app, let i = rows.firstIndex(where: { $0.id == row.id }) {
                                rows[i].name = name
                            }
                        }, queue: { page = .queue })
                    } else {
                        Inspector(client: client, item: row, progress: progress)
                    }
                }
                .id([client.base.absoluteString, current.rawValue, row.id, String(revision)])
            } else if selection.count > 1 {
                ContentUnavailableView("\(chosen.count)개 선택", systemImage: "checkmark.circle")
            } else if client == nil {
                ContentUnavailableView {
                    Label("ComfyUI 서버 연결", systemImage: "server.rack")
                } description: {
                    Text("서버를 추가해 워크플로우와 애셋을 살펴보세요.")
                } actions: {
                    Button("서버 추가…") { connecting = true }.buttonStyle(.borderedProminent)
                }
            } else {
                ContentUnavailableView("항목을 선택하세요", systemImage: current.symbol)
            }
        }
        .toolbarBackground(.hidden, for: .windowToolbar)
        .onAppear { if server == nil { server = servers.first; connecting = servers.isEmpty } }
        .sheet(item: $operation) { op in
            if let client {
                LibrarySheet(client: client, library: current, folder: folder, files: targets, action: op) {
                    revision += 1
                }
            }
        }
        .sheet(isPresented: $connecting, onDismiss: { editingServer = nil }) {
            ConnectSheet(initial: editingServer) { url, profile in
                if let original = editingServer, original != url {
                    servers.removeAll { $0 == original }
                    ServerProfile.remove(original)
                }
                if editingServer != nil || !servers.contains(url) || !profile.name.isEmpty || profile.avatar != nil {
                    profile.save(url)
                }
                changeServer(url)
                connecting = false
            }
        }
        .onChange(of: search) { selection.formIntersection(Set(results.map(\.id))) }
        .onChange(of: filter) { selection.removeAll() }
        .onChange(of: page) { filter = .all; folder = ""; search = ""; selection.removeAll() }
        .onChange(of: selected) {
            if let row = results.first(where: { $0.id == selected }), row.kind == .folder {
                folder = row.path
                selection.removeAll()
                search = ""
            }
        }
        .task(id: server) { await listen() }
        .task(id: [server ?? "", current.rawValue, String(queueRevision)]) { await poll() }
        .task(id: [server ?? "", current.rawValue, folder, String(revision)]) { await reload() }
    }

    @ViewBuilder private func shortcuts(_ items: [Library]) -> some View {
        ForEach(items) { item in
            Label { Text(item.title) } icon: { Image(systemName: item.symbol).foregroundStyle(item.accent) }.tag(item).badge(item == .queue ? queueCount : 0)
        }
    }

    @ViewBuilder private var listing: some View {
        if loading {
            ProgressView().controlSize(.small)
        } else if let failure {
            ContentUnavailableView {
                Label("조회 실패", systemImage: "exclamationmark.triangle")
            } description: { Text(failure) } actions: {
                Button("다시 시도") { revision += 1 }
            }
        } else if server == nil {
            ContentUnavailableView("서버 없음", systemImage: "network")
        } else if results.isEmpty {
            if !search.isEmpty { ContentUnavailableView.search(text: search) }
            else if current == .app {
                ContentUnavailableView {
                    Label("앱 플로우 없음", systemImage: current.symbol)
                } description: {
                    Text("서버 플로우에서 워크플로우를 선택해 입력을 구성하세요.")
                } actions: {
                    Button("서버 플로우 보기") { page = .workflow }
                }
            } else { ContentUnavailableView("\(current.title) 없음", systemImage: current.symbol) }
        } else {
            List(results, selection: $selection) { row in
                HStack(spacing: 10) {
                    if row.mediaType?.conforms(to: .image) == true, let url = row.preview {
                        AsyncImage(url: url) { image in image.resizable().scaledToFill() }
                            placeholder: { SymbolTile(symbol: "photo", tint: .blue, size: 38) }
                            .frame(width: 38, height: 38).clipShape(RoundedRectangle(cornerRadius: 7))
                    } else {
                        SymbolTile(symbol: row.kind == .flow ? current.symbol : row.symbol,
                                   tint: row.kind == .folder ? .blue : (row.symbol == "music.note" ? .pink : current.accent), size: 38)
                    }
                    VStack(alignment: .leading, spacing: 3) {
                        Text(row.name).fontWeight(.medium).lineLimit(2).truncationMode(.middle)
                        if row.kind == .job, let progress, progress.id == row.id {
                            ProgressView(value: progress.value, total: progress.max)
                        }
                        if !row.subtitle.isEmpty && row.name != row.subtitle {
                            Text(row.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                    }
                    if row.kind == .folder { Spacer(); Image(systemName: "chevron.right").foregroundStyle(.secondary) }
                }.frame(maxWidth: .infinity, minHeight: 38, alignment: .leading)
                .padding(.vertical, 7)
                .contentShape(Rectangle())
                .contextMenu {
                    if row.kind == .asset || row.kind == .flow {
                        actions(selection.contains(row.id) ? chosen : [row])
                    }
                }
            }.listStyle(.inset(alternatesRowBackgrounds: false))
        }
    }

    private func changeServer(_ url: String?) {
        server = url
        if let url { servers = [url] + servers.filter { $0 != url } }
        UserDefaults.standard.set(servers, forKey: "servers")
        folder = ""; selection.removeAll(); search = ""; revision += 1
    }

    private func forget(_ url: String) {
        ServerProfile.remove(url)
        servers.removeAll { $0 == url }
        changeServer(servers.first)
    }

    private func listen() async {
        live = false
        queueCount = 0
        progress = nil
        guard let client else { return }
        while !Task.isCancelled {
            do {
                try await client.observe { type, update in
                    guard !Task.isCancelled else { return }
                    live = true
                    switch type {
                    case "progress": progress = update
                    case "status": queueRevision += 1
                    case "execution_success", "execution_error", "execution_interrupted":
                        progress = nil
                        queueRevision += 1
                        if current == .output && operation == nil && selection.isEmpty { revision += 1 }
                    default: break
                    }
                }
            } catch {
                guard !Task.isCancelled else { return }
                live = false
                progress = nil
                try? await Task.sleep(for: .seconds(5))
            }
        }
    }

    private func poll() async {
        guard let client else { return }
        while !Task.isCancelled {
            do {
                let jobs = try await client.list(.queue)
                try Task.checkCancellation()
                queueCount = jobs.count
                if current == .queue && !loading {
                    rows = jobs
                    failure = nil
                    selection.formIntersection(Set(jobs.map(\.id)))
                }
            } catch {
                guard !Task.isCancelled else { return }
                if current == .queue && !loading { failure = error.localizedDescription }
            }
            try? await Task.sleep(for: .seconds(current == .queue ? 3 : 15))
        }
    }

    private func reload() async {
        rows = []; selection.removeAll(); failure = nil; loading = false
        guard let client else { return }
        loading = true
        do {
            let response = try await client.list(current, folder: folder)
            guard !Task.isCancelled else { return }
            rows = response
        } catch {
            guard !Task.isCancelled else { return }
            failure = error.localizedDescription + (current.isFlow || current == .queue ? "" : "\nComfyUI-Comfyroid 확장을 확인하세요.")
        }
        loading = false
    }
}

struct ConnectSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var address = "http://127.0.0.1:8188"
    @State private var failure: String?
    @State private var busy = false
    @State private var attempt = 0
    @State private var profile = ServerProfile(nil)
    let initial: String?
    let onConnect: (String, ServerProfile) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Label(initial == nil ? "ComfyUI 서버 추가" : "서버 편집", systemImage: "server.rack").font(.headline)
            HStack {
                Button { profile.chooseAvatar() } label: { profile.icon(32) }.help("서버 사진 선택")
                if profile.avatar != nil { Button("사진 제거") { profile.avatar = nil } }
                TextField("서버 이름", text: $profile.name).textFieldStyle(.roundedBorder)
            }.disabled(busy)
            TextField("서버 주소", text: $address).textFieldStyle(.roundedBorder).disabled(busy)
            if let failure { Text(failure).foregroundStyle(.red) }
            HStack {
                if busy { ProgressView().controlSize(.small) }
                Spacer()
                Button("취소") { dismiss() }.keyboardShortcut(.cancelAction)
                Button("연결") { attempt += 1 }.keyboardShortcut(.defaultAction).disabled(busy || address.isEmpty)
            }
        }
        .padding(22).frame(width: 420)
        .onAppear {
            if let initial { address = initial; profile = ServerProfile(initial) }
        }
        .task(id: attempt) {
            guard attempt > 0 else { return }
            busy = true; failure = nil
            defer { busy = false }
            do {
                let client = try ComfyClient(address)
                _ = try await client.list(.queue)
                try Task.checkCancellation()
                onConnect(client.base.absoluteString, profile)
            } catch {
                if !Task.isCancelled { failure = error.localizedDescription }
            }
        }
    }
}

import AppKit
import SwiftUI
import ComfyClient

@main
struct ComfyroidApp: App {
    var body: some Scene {
        WindowGroup("Comfyroid") {
            Workspace()
                .frame(minWidth: 820, minHeight: 520)
        }
        .defaultSize(width: 1120, height: 730)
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
    @State private var servers = UserDefaults.standard.stringArray(forKey: "servers") ?? []
    @State private var server: String?
    @State private var connecting = false
    @State private var page: Library? = .app
    @State private var folder = ""
    @State private var selected: String?
    @State private var search = ""
    @State private var revision = 0
    @State private var rows: [Item] = []
    @State private var loading = false
    @State private var failure: String?

    private var client: ComfyClient? { server.flatMap { try? ComfyClient($0) } }
    private var current: Library { page ?? .app }
    private var results: [Item] {
        search.isEmpty ? rows : rows.filter {
            $0.name.localizedCaseInsensitiveContains(search) || $0.subtitle.localizedCaseInsensitiveContains(search)
        }
    }

    var body: some View {
        NavigationSplitView {
            List(selection: $page) {
                Section("워크플로우") { shortcuts([.app, .workflow, .queue]) }
                Section("애셋") { shortcuts([.output, .input, .archive]) }
            }
            .navigationSplitViewColumnWidth(min: 150, ideal: 192, max: 280)
            .safeAreaInset(edge: .bottom) {
                Menu {
                    ForEach(servers, id: \.self) { url in
                        Button(url) { changeServer(url) }
                        .contextMenu { Button("목록에서 제거") { forget(url) } }
                    }
                    Divider()
                    Button("서버 추가…", systemImage: "plus") { connecting = true }
                    if let server {
                        Button("현재 서버 제거", systemImage: "minus.circle") { forget(server) }
                    }
                } label: {
                    Label(server ?? "서버 연결", systemImage: "server.rack").lineLimit(1)
                }
                .help(server ?? "서버 연결").padding(10)
            }
        } content: {
            listing
                .navigationTitle(folder.isEmpty ? current.title : (folder as NSString).lastPathComponent)
                .navigationSubtitle(server == nil ? "" : "\(results.count)개")
                .navigationSplitViewColumnWidth(min: 230, ideal: 330, max: 540)
                .searchable(text: $search, placement: .toolbar, prompt: "이름, 형식")
                .toolbar {
                    if !folder.isEmpty {
                        Button("상위 폴더", systemImage: "chevron.left") {
                            folder = (folder as NSString).deletingLastPathComponent
                            search = ""
                        }.keyboardShortcut("[")
                    }
                    Button("새로고침", systemImage: "arrow.clockwise") { revision += 1 }
                        .disabled(client == nil).keyboardShortcut("r")
                    Button("서버 추가", systemImage: "plus") { connecting = true }
                        .keyboardShortcut("k")
                }
        } detail: {
            if let client, let row = results.first(where: { $0.id == selected }) {
                Inspector(client: client, item: row)
                    .id(row.id + String(revision))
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
        .onAppear { if server == nil { server = servers.first; connecting = servers.isEmpty } }
        .sheet(isPresented: $connecting) {
            ConnectSheet { url in
                servers = Array(([url] + servers.filter { $0 != url }).prefix(12))
                changeServer(url)
                connecting = false
            }
        }
        .onChange(of: page) { folder = ""; search = ""; selected = nil }
        .onChange(of: selected) {
            if let row = rows.first(where: { $0.id == selected }), row.kind == .folder {
                folder = row.path
                selected = nil
                search = ""
            }
        }
        .task(id: [server ?? "", current.rawValue, folder, String(revision)]) { await reload() }
    }

    @ViewBuilder private func shortcuts(_ items: [Library]) -> some View {
        ForEach(items) { item in Label(item.title, systemImage: item.symbol).tag(item) }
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
            else { ContentUnavailableView("\(current.title) 없음", systemImage: current.symbol) }
        } else {
            List(results, selection: $selected) { row in
                HStack {
                    Image(systemName: row.symbol).foregroundStyle(.tint).frame(width: 22)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(row.name).lineLimit(1).truncationMode(.middle)
                        if !row.subtitle.isEmpty {
                            Text(row.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                    }
                    if row.kind == .folder { Spacer(); Image(systemName: "chevron.right").foregroundStyle(.secondary) }
                }.padding(.vertical, 4)
            }
        }
    }

    private func changeServer(_ url: String?) {
        server = url
        if let url { servers = [url] + servers.filter { $0 != url } }
        UserDefaults.standard.set(servers, forKey: "servers")
        folder = ""; selected = nil; search = ""; revision += 1
    }

    private func forget(_ url: String) {
        servers.removeAll { $0 == url }
        changeServer(servers.first)
    }

    private func reload() async {
        rows = []; selected = nil; failure = nil; loading = false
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
    let onConnect: (String) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Label("ComfyUI 서버 추가", systemImage: "server.rack").font(.headline)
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
        .task(id: attempt) {
            guard attempt > 0 else { return }
            busy = true; failure = nil
            defer { busy = false }
            do {
                let client = try ComfyClient(address)
                _ = try await client.list(.queue)
                try Task.checkCancellation()
                onConnect(client.base.absoluteString)
            } catch {
                if !Task.isCancelled { failure = error.localizedDescription }
            }
        }
    }
}

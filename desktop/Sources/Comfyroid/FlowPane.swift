import ComfyClient
import SwiftUI
import UniformTypeIdentifiers

struct FlowPane: View {
    let client: ComfyClient
    let item: Item
    let saved: (String) -> Void
    let queue: () -> Void
    @State private var workflow: Workflow?
    @State private var values: [String:String] = [:]
    @State private var browsing = false
    @State private var editing = false
    @State private var busy = false
    @State private var archiveAlbum = true
    @State private var uploading = false
    @State private var error: String?
    @State private var receipt: String?
    @State private var revision = 0
    @State private var collapsed = Set<Int>()

    var body: some View {
        Group {
            if let workflow {
                VStack(spacing: 0) {
                    header(workflow)
                    Divider()
                    ScrollView {
                        VStack(alignment: .leading, spacing: 22) {
                            if let error { Notice(message: error) }
                            if let receipt {
                                HStack {
                                    Label("큐에 추가됨 · " + receipt.prefix(8), systemImage: "checkmark.circle.fill")
                                        .foregroundStyle(.green)
                                    Spacer()
                                    Button("실행 큐 보기", action: queue)
                                }
                            }
                            if !workflow.missing.isEmpty {
                                Notice(message: "서버에 없는 노드 · " + workflow.missing.joined(separator: ", "))
                            }
                            if workflow.layout.sections.flatMap(\.fields).isEmpty {
                                ContentUnavailableView("입력 항목 없음", systemImage: "slider.horizontal.3",
                                                       description: Text("현재 워크플로우의 설정으로 실행할 수 있습니다."))
                            }
                            if workflow.fields.values.contains(where: { $0.albumAsset == .songs }) {
                                Toggle(isOn: $archiveAlbum) {
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text("앨범 생성 후 원본 곡 자동 보관").fontWeight(.medium)
                                        Text("선택한 원본을 보관의 앨범명 폴더로 옮깁니다. 완성본은 생성됨에 남습니다.")
                                            .font(.callout).foregroundStyle(.secondary)
                                    }
                                }.toggleStyle(.switch)
                            }
                            ForEach(workflow.layout.sections.indices, id: \.self) { i in
                                let group = workflow.layout.sections[i]
                                if !group.fields.isEmpty {
                                    section(group, index: i, workflow: workflow)
                                }
                            }
                        }
                        .frame(maxWidth: 800).padding(26).frame(maxWidth: .infinity)
                    }
                    .background(Color(nsColor: .windowBackgroundColor))
                    .disabled(busy)
                }
                .sheet(isPresented: $browsing) {
                    NodeBrowser(client: client, workflow: workflow, values: $values, uploading: $uploading)
                }
                .sheet(isPresented: $editing) {
                    FlowEditor(client: client, workflow: workflow, fallback: item.name) { updated in
                        apply(updated)
                        saved(updated.layout.name ?? (item.path as NSString).lastPathComponent)
                        editing = false
                    }
                }
            } else if let error {
                ContentUnavailableView {
                    Label("워크플로우를 열 수 없습니다", systemImage: "exclamationmark.triangle")
                } description: { Text(error) } actions: { Button("다시 시도") { revision += 1 } }
            } else { ProgressView("입력 불러오는 중…") }
        }
        .task(id: revision) {
            do {
                error = nil
                apply(try await client.workflow(item.path))
            } catch { if !Task.isCancelled { self.error = error.localizedDescription } }
        }
    }

    private func apply(_ flow: Workflow) {
        workflow = flow
        values = flow.defaults
        receipt = nil
        error = nil
        collapsed = []
    }

    private func header(_ flow: Workflow) -> some View {
        HStack(spacing: 12) {
            SymbolTile(symbol: flow.registered ? "square.stack.3d.up.fill" : "point.3.connected.trianglepath.dotted", tint: .teal, size: 42)
            VStack(alignment: .leading, spacing: 4) {
                Text(flow.layout.name ?? item.name).font(.title2.bold()).lineLimit(2).textSelection(.enabled)
                Text("노드 \(flow.nodeCount)개  ·  입력 \(flow.layout.sections.flatMap(\.fields).count)개")
                    .foregroundStyle(.secondary).font(.callout)
            }.frame(maxWidth: .infinity, alignment: .leading)
            Button { browsing = true; receipt = nil; error = nil } label: {
                Label("노드 연결", systemImage: "point.3.connected.trianglepath.dotted").labelStyle(.iconOnly)
            }.help("노드 연결과 입력 보기")
            Button { values = flow.defaults; receipt = nil; error = nil } label: {
                Label("입력 초기화", systemImage: "arrow.counterclockwise").labelStyle(.iconOnly)
            }.help("실행 입력을 기본값으로 되돌리기").disabled(values == flow.defaults)
            Button { editing = true } label: {
                Label(flow.registered ? "편집" : "앱 플로우 추가", systemImage: flow.registered ? "pencil" : "plus")
            }.help("앱 플로우 편집").keyboardShortcut("e")
            Button { run(flow) } label: {
                Label(busy ? "전송 중" : "실행", systemImage: "play.fill").padding(.horizontal, 4)
            }
            .keyboardShortcut(.return, modifiers: .command)
            .buttonStyle(.borderedProminent).disabled(!flow.missing.isEmpty)
        }
        .controlSize(.large).disabled(busy || uploading).padding(.horizontal, 24).padding(.vertical, 18)
    }

    private func section(_ section: FlowSection, index: Int, workflow: Workflow) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Button {
                withAnimation(.easeInOut(duration: 0.16)) {
                    if !collapsed.insert(index).inserted { collapsed.remove(index) }
                }
            } label: {
                HStack {
                    Image(systemName: "chevron.right").font(.caption.bold())
                        .rotationEffect(.degrees(collapsed.contains(index) ? 0 : 90)).foregroundStyle(.secondary)
                    Text(section.title).font(.headline)
                    Text("\(section.fields.count)").font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                }
            }.buttonStyle(.plain)
            if !collapsed.contains(index) {
                VStack(spacing: 0) {
                    ForEach(section.fields) { ref in
                        if let field = workflow.fields[ref.id] {
                            if ref.id != section.fields.first?.id { Divider() }
                            InputRow(client: client, field: field, label: ref.label ?? field.title,
                                     value: Binding(get: { values[field.id] ?? field.original },
                                        set: { values[field.id] = $0; error = nil; receipt = nil }),
                                     uploading: $uploading)
                                .padding(.vertical, 13)
                        } else {
                            Label(ref.input + " · 원본 입력을 찾지 못했습니다", systemImage: "exclamationmark.triangle")
                                .foregroundStyle(.secondary).padding()
                        }
                    }
                }
                .padding(.horizontal, 16).background(.background, in: RoundedRectangle(cornerRadius: 14))
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(.separator.opacity(0.5), lineWidth: 0.5))
            }
        }
    }

    private func run(_ flow: Workflow) {
        guard !busy else { return }
        busy = true; receipt = nil; error = nil
        let snapshot = values
        let archive = archiveAlbum && flow.fields.values.contains { $0.albumAsset == .songs }
        Task {
            defer { busy = false }
            do { receipt = try await client.enqueue(flow, values: snapshot, archiveAlbum: archive) }
            catch { self.error = error.localizedDescription }
        }
    }
}

struct SymbolTile: View {
    let symbol: String
    let tint: Color
    var size: CGFloat = 32
    var body: some View {
        Image(systemName: symbol).font(.system(size: size * 0.46, weight: .medium))
            .foregroundStyle(tint)
            .frame(width: size, height: size)
            .background(tint.opacity(0.13), in: RoundedRectangle(cornerRadius: size * 0.27))
    }
}

struct Notice: View {
    let message: String
    var body: some View {
        Label(message, systemImage: "exclamationmark.triangle.fill")
            .foregroundStyle(.orange).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
    }
}

struct InputRow: View {
    let client: ComfyClient
    let field: Field
    let label: String
    @Binding var value: String
    @Binding var uploading: Bool
    @State private var importing = false
    @State private var progress = false
    @State private var error: String?
    @State private var additions: [String] = []
    @State private var choosing = false

    private var choices: [String] {
        var seen = Set<String>()
        return (additions + field.choices + [value]).filter { seen.insert($0).inserted }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let role = field.albumAsset {
                AlbumInput(client: client, role: role, title: label, value: $value, uploading: $uploading)
            } else if field.multiline && field.choices.isEmpty {
                HStack {
                    caption
                    Spacer()
                    Text("\(value.count)자").font(.caption.monospacedDigit()).foregroundStyle(.tertiary)
                }
                TextEditor(text: $value).font(.body).scrollContentBackground(.hidden)
                    .padding(8).frame(height: 128).background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 8))
                    .accessibilityLabel(label)
            } else {
                HStack(spacing: 14) {
                    caption.frame(minWidth: 90, maxWidth: 210, alignment: .leading)
                    control.frame(maxWidth: .infinity, alignment: .trailing)
                }
            }
            if let error { Notice(message: error) }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [
            field.upload == "audio" ? .audio : field.upload == "video" ? .movie : .image
        ]) { result in
            if case .success(let url) = result { upload(url) }
        }
        .sheet(isPresented: $choosing) {
            ChoiceSheet(title: label, options: choices, selection: $value, client: field.upload == nil ? nil : client)
        }
    }

    private var caption: some View {
        Text(label).fontWeight(.medium).fixedSize(horizontal: false, vertical: true)
            .help("#\(field.ref.nodeId) · \(field.ref.input)")
    }

    @ViewBuilder private var control: some View {
        if field.kind == "BOOLEAN" {
            Toggle(label, isOn: Binding(get: { value == "true" }, set: { value = String($0) }))
                .toggleStyle(.switch).labelsHidden()
        } else if field.upload != nil || field.choices.count > 20 {
            HStack {
                Button { choosing = true } label: {
                    Label(value.isEmpty ? "파일 선택" : value, systemImage: field.upload == nil ? "list.bullet" : "folder")
                        .lineLimit(1).truncationMode(.middle)
                }.disabled(uploading)
                if field.upload != nil {
                    if progress { ProgressView().controlSize(.small) }
                    else {
                        Button { importing = true } label: { Image(systemName: "arrow.up.doc") }
                            .help("Mac에서 서버로 업로드").disabled(uploading)
                    }
                }
            }
        } else if !field.choices.isEmpty {
            Picker(label, selection: $value) {
                ForEach(choices, id: \.self) { Text($0.isEmpty ? "없음" : $0).tag($0) }
            }.labelsHidden().fixedSize(horizontal: false, vertical: true)
        } else {
            HStack {
                TextField(label, text: $value).labelsHidden().textFieldStyle(.roundedBorder)
                    .multilineTextAlignment(field.kind == "STRING" ? .leading : .trailing)
                if field.kind == "INT" || field.kind == "FLOAT" {
                    Stepper(label, onIncrement: { step(1) }, onDecrement: { step(-1) }).labelsHidden()
                }
            }
        }
    }

    private func step(_ direction: Int) {
        guard let number = Decimal(string: value, locale: Locale(identifier: "en_US_POSIX")) else { return }
        let next = NSDecimalNumber(decimal: number + Decimal(direction) / (field.kind == "INT" ? 1 : 10))
        if next.doubleValue >= (field.minimum ?? -.infinity), next.doubleValue <= (field.maximum ?? .infinity) {
            value = next.stringValue
        }
    }

    private func upload(_ url: URL) {
        uploading = true; progress = true; error = nil
        Task {
            let scoped = url.startAccessingSecurityScopedResource()
            defer {
                if scoped { url.stopAccessingSecurityScopedResource() }
                uploading = false; progress = false
            }
            do {
                let path = try await client.upload(url)
                additions.append(path)
                value = path
            } catch { self.error = error.localizedDescription }
        }
    }
}

private struct ChoiceSheet: View {
    let title: String
    let options: [String]
    @Binding var selection: String
    let client: ComfyClient?
    @State private var preview: Item?
    @State private var assets: [String: Item] = [:]
    @Environment(\.dismiss) var dismiss
    @State private var query = ""
    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(title).font(.headline)
            TextField("검색", text: $query).textFieldStyle(.roundedBorder)
            List(options.filter { query.isEmpty || $0.localizedCaseInsensitiveContains(query) }, id: \.self) { option in
                Button {
                    selection = option
                    dismiss()
                } label: {
                    HStack {
                        if let file = assets[option], file.mediaType?.conforms(to: .image) == true {
                            AsyncImage(url: file.preview) { image in image.resizable().scaledToFit() }
                                placeholder: { Image(systemName: "photo") }.frame(width: 44, height: 44)
                        }
                        Text(option.isEmpty ? "없음" : option)
                        Spacer()
                        if selection == option { Image(systemName: "checkmark").foregroundStyle(.tint) }
                    }.contentShape(Rectangle())
                }.buttonStyle(.plain)
                if let file = assets[option] {
                    Button("미리보기") { preview = file }.buttonStyle(.link)
                }
            }
            .task {
                if let client, let rows = try? await client.list(.input) {
                    for row in rows { assets[row.path] = row }
                }
            }
            .sheet(item: $preview) { file in
                if let client {
                    VStack {
                        Inspector(client: client, item: file, progress: nil)
                        Button("닫기") { preview = nil }.keyboardShortcut(.cancelAction)
                    }.padding().frame(width: 650, height: 480)
                }
            }
            HStack { Spacer(); Button("취소") { dismiss() }.keyboardShortcut(.cancelAction) }
        }.padding(20).frame(width: 480,height: 420)
    }
}

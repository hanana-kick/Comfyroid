import ComfyClient
import SwiftUI

struct FlowEditor: View {
    let client: ComfyClient
    let workflow: Workflow
    let fallback: String
    let onSave: (Workflow) -> Void
    @State private var layout: FlowLayout
    @State private var selection: String?
    @State private var busy = false
    @State private var uploading = false
    @State private var error: String?
    @Environment(\.dismiss) private var dismiss

    init(client: ComfyClient, workflow: Workflow, fallback: String, onSave: @escaping (Workflow) -> Void) {
        self.client = client
        self.workflow = workflow
        self.fallback = fallback
        self.onSave = onSave
        _layout = State(initialValue: workflow.layout)
        _selection = State(initialValue: workflow.layout.sections.flatMap(\.fields).first?.id ?? workflow.layout.hidden.first?.id)
    }

    private var selected: FieldRef? {
        (layout.sections.flatMap(\.fields) + layout.hidden).first { $0.id == selection }
    }

    private func section(_ id: String) -> Int? {
        layout.sections.firstIndex { $0.fields.contains { $0.id == id } }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                SymbolTile(symbol: "slider.horizontal.3", tint: .teal)
                Text(workflow.registered ? "앱 플로우 편집" : "앱 플로우 추가").font(.title3.bold())
                Spacer()
                Button("취소") { dismiss() }.keyboardShortcut(.cancelAction)
                Button("서버에 저장", action: save).keyboardShortcut("s").buttonStyle(.borderedProminent)
            }.padding(18)
            Divider()
            HStack(spacing: 0) {
                VStack(spacing: 0) {
                    List(selection: $selection) {
                        ForEach(layout.sections.indices, id: \.self) { i in
                            Section {
                                ForEach(layout.sections[i].fields) { ref in row(ref) }
                            } header: { sectionHeader(i) }
                        }
                        if !layout.hidden.isEmpty {
                            Section("숨긴 입력") {
                                ForEach(layout.hidden) { ref in row(ref).foregroundStyle(.secondary) }
                            }
                        }
                    }
                    .listStyle(.inset)
                    Divider()
                    HStack {
                        Button("섹션 추가", systemImage: "plus") {
                            layout.sections.append(FlowSection(title: "새 섹션 \(layout.sections.count+1)"))
                        }
                        Spacer()
                        Button { shift(-1) } label: { Image(systemName: "arrow.up") }.disabled(!canShift(-1))
                        Button { shift(1) } label: { Image(systemName: "arrow.down") }.disabled(!canShift(1))
                    }.padding(12)
                }.frame(width: 290)
                Divider()
                Form {
                    Section("표시 이름") {
                        TextField("앱 플로우", text: Binding(get: { layout.name ?? fallback }, set: { layout.name = $0 }))
                    }
                    if let selected {
                        properties(selected)
                    } else {
                        Text("왼쪽에서 편집할 입력을 선택하세요.").foregroundStyle(.secondary)
                    }
                }.formStyle(.grouped)
            }
            Divider()
            HStack {
                if busy { ProgressView().controlSize(.small) }
                if let error { Notice(message: error) }
                else { Label("실행 중에 입력한 값은 저장되지 않습니다.", systemImage: "info.circle").foregroundStyle(.secondary) }
                Spacer()
            }.padding(14)
        }
        .disabled(busy || uploading).interactiveDismissDisabled()
        .frame(width: 782, height: 552)
    }

    private func row(_ ref: FieldRef) -> some View {
        Label(ref.label ?? workflow.fields[ref.id]?.title ?? ref.input,
              systemImage: section(ref.id) == nil ? "eye.slash" : "slider.horizontal.2.square")
            .lineLimit(1).tag(ref.id)
    }

    private func sectionHeader(_ i: Int) -> some View {
        HStack(spacing: 8) {
            TextField("섹션 제목", text: Binding(get: {
                layout.sections.indices.contains(i) ? layout.sections[i].title : ""
            }, set: { if layout.sections.indices.contains(i) { layout.sections[i].title = $0 } }))
            Menu {
                Button("위로 이동") { layout.sections.swapAt(i, i-1) }.disabled(i == 0)
                Button("아래로 이동") { layout.sections.swapAt(i, i+1) }.disabled(i+1 == layout.sections.count)
                Button("이전 섹션과 합치기") {
                    let removed = layout.sections.remove(at: i)
                    layout.sections[i-1].fields += removed.fields
                }.disabled(i == 0)
                if layout.sections[i].fields.isEmpty { Button("빈 섹션 삭제") { layout.sections.remove(at: i) } }
            } label: { Image(systemName: "ellipsis.circle") }
            .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize()
        }
    }

    private func properties(_ ref: FieldRef) -> some View {
        Group {
            Section("입력") {
                LabeledContent("원본", value: "#\(ref.nodeId) · \(ref.input)")
                TextField("라벨", text: Binding(get: { self.selected?.label ?? "" }, set: { new in
                    update(ref.id) { $0.label = new.isEmpty ? nil : new }
                }), prompt: Text(workflow.fields[ref.id]?.title ?? ref.input))
                Picker("섹션", selection: Binding(get: { section(ref.id) ?? -1 }, set: { value in
                    layout.move(ref.id, to: value == -1 ? nil : value)
                    selection = ref.id
                })) {
                    ForEach(layout.sections.indices, id: \.self) { i in Text(layout.sections[i].title).tag(i) }
                    Divider()
                    Text("숨기기").tag(-1)
                }
            }
            if let field = workflow.fields[ref.id] {
                Section("실행 기본값") {
                    InputRow(client: client, field: field, label: "값", value: Binding(
                        get: { self.selected?.defaultValue ?? field.original },
                        set: { value in update(ref.id) { $0.defaultValue = value } }), uploading: $uploading)
                        .id(field.id)
                    Button("워크플로우 값으로 복원") { update(ref.id) { $0.defaultValue = nil } }
                        .disabled(ref.defaultValue == nil)
                }
            }
        }
    }

    private func update(_ id: String, _ change: (inout FieldRef) -> Void) {
        if let i = section(id), let j = layout.sections[i].fields.firstIndex(where: { $0.id == id }) {
            change(&layout.sections[i].fields[j])
        } else if let j = layout.hidden.firstIndex(where: { $0.id == id }) {
            change(&layout.hidden[j])
        }
    }

    private func canShift(_ delta: Int) -> Bool {
        guard let id = selection, let i = section(id), let j = layout.sections[i].fields.firstIndex(where: { $0.id == id }) else { return false }
        return layout.sections[i].fields.indices.contains(j + delta)
    }

    private func shift(_ delta: Int) {
        guard canShift(delta), let id = selection, let i = section(id),
              let j = layout.sections[i].fields.firstIndex(where: { $0.id == id }) else { return }
        layout.sections[i].fields.swapAt(j, j + delta)
    }

    private func save() {
        guard !busy, !uploading else { return }
        busy = true; error = nil
        if layout.name?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == true { layout.name = nil }
        Task {
            defer { busy = false }
            do { onSave(try await client.save(layout, for: workflow)) }
            catch { self.error = error.localizedDescription }
        }
    }
}

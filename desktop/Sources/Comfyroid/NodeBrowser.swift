import SwiftUI
import ComfyClient

struct NodeBrowser: View {
    let client: ComfyClient
    let workflow: Workflow
    @Binding var values: [String: String]
    @Binding var uploading: Bool
    @State private var selection: String?
    @State private var search = ""
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Label("노드 연결", systemImage: "point.3.connected.trianglepath.dotted").font(.headline)
                Spacer()
                TextField("노드 번호 또는 이름", text: $search).textFieldStyle(.roundedBorder).frame(width: 240)
                Button("완료") { dismiss() }.keyboardShortcut(.defaultAction).disabled(uploading)
            }.padding()
            Divider()
            HSplitView {
                List(visible, selection: $selection) { node in
                    VStack(alignment: .leading, spacing: 4) {
                        Text(node.title).lineLimit(2)
                        Text("#" + node.id + " · " + node.type).font(.caption).foregroundStyle(.secondary)
                    }.padding(.vertical, 4)
                }.frame(minWidth: 200, idealWidth: 245)
                ScrollView {
                    if let node = workflow.nodes.first(where: { $0.id == selection }) {
                        VStack(alignment: .leading, spacing: 16) {
                            Text(node.title).font(.title2.bold())
                            Text("#" + node.id + " · " + node.type).foregroundStyle(.secondary)
                            if !node.enabled { Text("비활성 또는 우회 노드") }
                            connections("입력 연결", node.inputs, "arrow.up.left")
                            connections("출력 연결", node.outputs, "arrow.down.right")
                            ForEach(workflow.fields.values.filter { $0.ref.nodeId == node.id }.sorted { $0.index < $1.index }) { field in
                                Divider()
                                InputRow(client: client, field: field, label: field.title,
                                         value: Binding(get: { values[field.id] ?? field.original },
                                                        set: { values[field.id] = $0 }), uploading: $uploading)
                                    .id(field.id)
                            }
                        }.frame(maxWidth: .infinity, alignment: .leading).padding(20)
                    }
                }.frame(minWidth: 450)
            }
        }.frame(width: 800, height: 500)
        .onAppear { selection = workflow.nodes.first?.id }
        .interactiveDismissDisabled(uploading)
    }

    private var visible: [FlowNode] {
        workflow.nodes.filter { search.isEmpty || ("#" + $0.id + " " + $0.title + " " + $0.type).localizedCaseInsensitiveContains(search) }
    }

    @ViewBuilder private func connections(_ title: String, _ ids: [String], _ symbol: String) -> some View {
        if !ids.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                Text(title).font(.headline)
                ForEach(Array(ids.enumerated()), id: \.offset) { _, id in
                    if let other = workflow.nodes.first(where: { $0.id == id }) {
                        Button { search = ""; selection = id } label: {
                            Label("#" + id + " · " + other.title, systemImage: symbol)
                        }.buttonStyle(.link)
                    }
                }
            }
        }
    }
}

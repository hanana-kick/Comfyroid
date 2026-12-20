import Foundation

private struct Port: Hashable {
    let node: String
    let slot: Int
    init(_ node: String, _ slot: Int) { self.node = node; self.slot = slot }
}

private enum Source {
    case link(Port), literal(Any)
}

private struct Socket {
    var name: String
    var kind: String
    var label: String
    var index: Int?
    var source: Source?
    var broken = false
}

private struct Schema {
    let raw: Object
    var descriptors: [String: [Any]] = [:]
    var required: [String] = []
    var ordered: [String] = []

    init(_ raw: Object) {
        self.raw = raw
        let input = raw["input"] as? Object
        let order = raw["input_order"] as? [String: [String]]
        for group in ["required", "optional"] {
            let fields = input?[group] as? [String: [Any]] ?? [:]
            if group == "required" { required = Array(fields.keys) }
            let names = order?[group] ?? (fields.count == 1 ? Array(fields.keys) : [])
            descriptors.merge(fields) { a, _ in a }
            ordered += names.filter { name in
                let spec = fields[name] ?? []
                let options = spec.dropFirst().first as? Object
                return options?["forceInput"] as? Bool != true &&
                    (spec.first is [Any] || ["INT","FLOAT","STRING","COMBO","BOOLEAN"].contains(text(spec.first)))
            }
        }
    }
}

private struct Node {
    let id: String
    let type: String
    let mode: Int
    let raw: Object
    let sockets: [Socket]
    let values: [Any]
    var enabled: Bool { mode != 2 && mode != 4 }
}

final class Compiler {
    private var schemas: [String: Schema] = [:]
    private var definitions: [String: Object] = [:]
    private var nodes: [String: Node] = [:]
    private var bridge: [Port: Source] = [:]
    private var visiting = Set<String>()
    private var output: Object = [:]
    private(set) var missing = Set<String>()
    static let virtual: Set<String> = ["SetNode","GetNode","Reroute","PrimitiveNode","Note","MarkdownNote"]

    init(_ root: Object, schemas data: [String: Data]) throws {
        for (name, data) in data { schemas[name] = Schema(try object(data)) }
        for definition in Self.subgraphs(root) {
            let key = text(definition["id"])
            guard definitions[key] == nil else { throw FlowError("중복된 서브그래프 ID") }
            definitions[key] = definition
        }
    }

    static func subgraphs(_ root: Object) -> [Object] {
        (root["definitions"] as? Object)?["subgraphs"] as? [Object] ?? []
    }

    private func links(_ graph: Object, prefix: String) throws -> [Port: Port] {
        var result: [Port: Port] = [:]
        for link in graph["links"] as? [Any] ?? [] {
            let row = link as? [Any] ?? []
            let obj = link as? Object
            func part(_ index: Int, _ key: String) -> String {
                text(row.indices.contains(index) ? row[index] : obj?[key])
            }
            let from = Port(prefix + part(1,"origin_id"), Int(part(2,"origin_slot")) ?? 0)
            let to = Port(prefix + part(3,"target_id"), Int(part(4,"target_slot")) ?? 0)
            guard result[to] == nil else { throw FlowError("중복된 연결 · \(to.node)") }
            result[to] = from
        }
        return result
    }

    private func slots(_ names: [String], values: [Any], type: String) -> [Int]? {
        if names.count == values.count { return Array(names.indices) }
        guard values.count == names.count + 1 else { return nil }
        if (["LoadImage","LoadImageMask"].contains(type) && text(values.last) == "image") ||
           (type == "LoadAudio" && names == ["audio"] && text(values.last).isEmpty) { return Array(names.indices) }
        let seeds = names.indices.filter { i in
            (names[i].lowercased().contains("seed") || type == "PrimitiveInt" || definitions[type] != nil)
                && values[i] is NSNumber && ["fixed","increment","decrement","randomize"].contains(text(values[i+1]))
        }
        guard seeds.count == 1, let seed = seeds.first else { return nil }
        return names.indices.map { $0 > seed ? $0 + 1 : $0 }
    }

    private func records(_ graph: Object, prefix: String = "") throws -> [Node] {
        let connections = try links(graph, prefix: prefix)
        var seen = Set<String>()
        return try (graph["nodes"] as? [Object] ?? []).map { raw in
            let id = prefix + text(raw["id"])
            let type = text(raw["type"])
            guard !type.isEmpty, id != prefix, seen.insert(id).inserted else { throw FlowError("잘못된 노드 ID · \(id)") }
            let values = raw["widgets_values"] as? [Any] ?? []
            let inputs = raw["inputs"] as? [Object] ?? []
            var sockets = inputs.enumerated().map { i, input in
                let source = connections[Port(id, i)].map(Source.link)
                return Socket(name: text(input["name"]), kind: text(input["type"]), label: text(input["label"]),
                              source: source, broken: source == nil && input["link"] != nil && !(input["link"] is NSNull))
            }
            var widget = inputs.indices.filter { inputs[$0]["widget"] is Object }
            if widget.count > values.count { widget.removeAll { sockets[$0].kind == "RESOLUTION_PREVIEW" } }
            if widget.isEmpty, !values.isEmpty, let schema = schemas[type] {
                let names = schema.ordered
                let existing = Set(sockets.map(\.name))
                let free = names.filter { !existing.contains($0) }
                var candidates: [[String: Int]] = []
                for list in [names, free] {
                    guard let indices = slots(list, values: values, type: type) else { continue }
                    var map: [String: Int] = [:]
                    for i in list.indices where !existing.contains(list[i]) { map[list[i]] = indices[i] }
                    if !candidates.contains(map) { candidates.append(map) }
                }
                if candidates.count == 1, let map = candidates.first {
                    for name in free {
                        if let slot = map[name] {
                            sockets.append(Socket(name: name, kind: "", label: "", index: slot, source: .literal(values[slot])))
                        }
                    }
                }
            } else if let indices = slots(widget.map { sockets[$0].name }, values: values, type: type) {
                for (i, slot) in zip(widget, indices) {
                    if sockets[i].source == nil && !sockets[i].broken {
                        sockets[i].index = slot
                        sockets[i].source = .literal(values[slot])
                    }
                }
            }
            return Node(id: id, type: type, mode: raw["mode"] as? Int ?? 0, raw: raw, sockets: sockets, values: values)
        }
    }

    func form(_ root: Object) throws -> [Field] {
        var fields: [Field] = []
        var ids = Set<String>()
        for node in try records(root) where node.enabled && !Self.virtual.contains(node.type) {
            var descriptors = schemas[node.type]?.descriptors ?? [:]
            let definition = definitions[node.type]
            if let definition {
                let boundary = text((definition["inputNode"] as? Object)?["id"])
                for child in try records(definition) {
                    for socket in child.sockets {
                        if case .link(let port) = socket.source, port.node == boundary,
                           node.sockets.indices.contains(port.slot), let spec = schemas[child.type]?.descriptors[socket.name] {
                            descriptors[node.sockets[port.slot].name] = spec
                        }
                    }
                }
            } else if schemas[node.type] == nil { missing.insert(node.type) }
            let title = (definition?["name"] as? String) ?? (node.raw["title"] as? String) ?? node.type
            for socket in node.sockets {
                guard let index = socket.index, case .literal(let value) = socket.source,
                      value is String || value is NSNumber else { continue }
                let spec = descriptors[socket.name] ?? []
                let config = spec.dropFirst().first as? Object ?? [:]
                let kind = spec.first is [Any] ? "COMBO" : (spec.first as? String ?? socket.kind)
                guard ["STRING","INT","FLOAT","COMBO","BOOLEAN"].contains(kind),
                      config["forceInput"] as? Bool != true, config["multiselect"] as? Bool != true else { continue }
                let choices = spec.first as? [String] ?? config["options"] as? [String] ?? []
                let upload = ["audio","image","video"].first { config[$0 + "_upload"] as? Bool == true }
                if kind == "COMBO" && choices.isEmpty && upload == nil { continue }
                let ref = FieldRef(nodeId: node.id, input: socket.name)
                guard ids.insert(ref.id).inserted else { throw FlowError("중복 입력 · \(socket.name)") }
                let multiline = config["multiline"] as? Bool == true || text(value).contains("\n")
                fields.append(Field(ref: ref, title: socket.label.isEmpty ? socket.name : socket.label, group: title,
                                    kind: kind, original: text(value), choices: choices, multiline: multiline, upload: upload,
                                    albumAsset: node.type == "HanaMusicAlbum" ? AlbumAsset(rawValue: socket.name) : nil,
                                    minimum: config["min"] as? Double, maximum: config["max"] as? Double, index: index))
            }
        }
        return fields
    }

    private func expand(_ graph: Object, prefix: String, stack: Set<String>) throws {
        let items = try records(graph, prefix: prefix)
        let setters = Dictionary(grouping: items.filter { $0.enabled && $0.type == "SetNode" }) { text($0.values.first) }
        for node in items {
            guard nodes.count < 50000, nodes[node.id] == nil else { throw FlowError("노드 수 또는 ID 오류") }
            nodes[node.id] = node
            guard node.enabled else { continue }
            if let sub = definitions[node.type] {
                let ports = sub["inputs"] as? [Object] ?? []
                guard stack.count < 32, !stack.contains(node.type), ports.map({ text($0["name"]) }) == node.sockets.map(\.name),
                      let start = (sub["inputNode"] as? Object)?["id"], let end = (sub["outputNode"] as? Object)?["id"]
                else { throw FlowError("서브그래프 연결 오류 · #\(node.id)") }
                let child = node.id + ":"
                for (index, socket) in node.sockets.enumerated() {
                    bridge[Port(child + text(start), index)] = socket.source
                }
                for (target, source) in try links(sub, prefix: child) where target.node == child + text(end) {
                    bridge[Port(node.id, target.slot)] = .link(source)
                }
                try expand(sub, prefix: child, stack: stack.union([node.type]))
            } else if node.type == "GetNode" || node.type == "SetNode" {
                let matches = setters[text(node.values.first)] ?? []
                if matches.count == 1 { bridge[Port(node.id,0)] = matches.first?.sockets.first?.source }
            }
        }
    }

    private func resolve(_ input: Socket) throws -> Any? {
        var source = input.source
        var seen = Set<Port>()
        while let current = source {
            switch current {
            case .literal(let value): return value
            case .link(let port):
                guard seen.insert(port).inserted else { throw FlowError("순환 연결 · #\(port.node)") }
                if let next = bridge[port] { source = next; continue }
                guard let parent = nodes[port.node] else { throw FlowError("연결을 찾을 수 없습니다 · #\(port.node)") }
                if parent.mode == 2 { return nil }
                if parent.type == "PrimitiveNode" { return parent.values.first }
                if parent.type == "Reroute" { source = parent.sockets.first?.source; continue }
                if parent.mode == 4 {
                    let candidates = parent.sockets.enumerated().filter {
                        if case .link = $0.element.source { return [$0.element.kind, "*"].contains(input.kind) || $0.element.kind == "*" }
                        return false
                    }
                    guard let match = candidates.first(where: { $0.offset == port.slot }) ?? (candidates.count == 1 ? candidates.first : nil)
                    else { throw FlowError("우회 연결을 확인하세요 · #\(port.node)") }
                    source = match.element.source
                    continue
                }
                try visit(parent)
                return [port.node, port.slot] as [Any]
            }
        }
        return nil
    }

    private func visit(_ node: Node) throws {
        if output[node.id] != nil { return }
        guard visiting.count < 512, visiting.insert(node.id).inserted else { throw FlowError("순환 또는 과도한 연결 · #\(node.id)") }
        defer { visiting.remove(node.id) }
        guard let schema = schemas[node.type] else { throw FlowError("노드 정의 없음 · \(node.type)") }
        var inputs: Object = [:]
        for socket in node.sockets {
            let base = String(socket.name.prefix { $0 != "." })
            let variable = ["COMFY_AUTOGROW_V3","COMFY_DYNAMICCOMBO_V3"].contains(text(schema.descriptors[base]?.first))
            if socket.broken { throw FlowError("끊어진 연결 · #\(node.id) \(socket.name)") }
            if schema.descriptors[socket.name] == nil && !variable {
                if case .link = socket.source { throw FlowError("알 수 없는 연결 · #\(node.id) \(socket.name)") }
                continue
            }
            if let value = try resolve(socket) { inputs[socket.name] = value }
        }
        for name in schema.required where inputs[name] == nil {
            if node.type == "ImageCompare" && name == "compare_view" { inputs[name] = NSNull(); continue }
            if text(schema.descriptors[name]?.first) == "COMFY_AUTOGROW_V3",
               inputs.keys.contains(where: { $0.hasPrefix(name + ".") }) { continue }
            throw FlowError("#\(node.id) \(node.type) · \(name) 입력이 필요합니다.")
        }
        output[node.id] = ["class_type": node.type, "inputs": inputs, "_meta": ["title": node.raw["title"] ?? node.type]]
    }

    func prompt(_ root: Object) throws -> Object {
        try expand(root, prefix: "", stack: [])
        for node in nodes.values where node.enabled && definitions[node.type] == nil &&
            !Self.virtual.contains(node.type) && schemas[node.type] == nil {
            throw FlowError("서버에서 노드 정의를 찾을 수 없습니다 · \(node.type)")
        }
        for node in nodes.values where node.enabled && schemas[node.type]?.raw["output_node"] as? Bool == true {
            try visit(node)
        }
        if output.isEmpty { throw FlowError("실행 가능한 출력 노드를 찾지 못했습니다.") }
        return output
    }
}

public struct FlowNode: Identifiable, Sendable {
    public let id: String
    public let title: String
    public let type: String
    public let inputs: [String]
    public let outputs: [String]
    public let enabled: Bool
}

extension Compiler {
    func diagram(_ root: Object) throws -> [FlowNode] {
        var inputs: [String: [String]] = [:]
        var outputs: [String: [String]] = [:]
        for (target, source) in try links(root, prefix: "").sorted(by: { $0.key.slot < $1.key.slot }) {
            inputs[target.node, default: []].append(source.node)
            outputs[source.node, default: []].append(target.node)
        }
        return try records(root).map { node in
            FlowNode(id: node.id, title: node.raw["title"] as? String ?? node.type, type: node.type,
                     inputs: inputs[node.id] ?? [], outputs: outputs[node.id] ?? [], enabled: node.enabled)
        }
    }
}

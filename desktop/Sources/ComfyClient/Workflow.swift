import Foundation

typealias Object = [String: Any]

struct FlowError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

func object(_ data: Data) throws -> Object {
    guard let value = try JSONSerialization.jsonObject(with: data) as? Object else { throw ClientError.unexpected }
    return value
}

func text(_ value: Any?) -> String {
    guard let value, !(value is NSNull) else { return "" }
    if let number = value as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() {
        return number.boolValue ? "true" : "false"
    }
    return String(describing: value)
}

public struct FieldRef: Codable, Sendable, Identifiable, Equatable {
    public let nodeId: String
    public let input: String
    public var label: String?
    public var defaultValue: String?
    public var id: String { "\(nodeId.count):\(nodeId)\(input)" }
}

public struct FlowSection: Codable, Sendable, Equatable {
    public var title: String
    public var fields: [FieldRef]
    public init(title: String, fields: [FieldRef] = []) {
        self.title = title
        self.fields = fields
    }
}

public struct FlowLayout: Codable, Sendable, Equatable {
    public var version = 1
    public var name: String?
    public var sections: [FlowSection] = []
    public var hidden: [FieldRef] = []
    public init() {}
    public init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        version = try values.decode(Int.self, forKey: .version)
        guard version == 1 else { throw FlowError("지원하지 않는 앱 플로우 버전입니다.") }
        name = try values.decodeIfPresent(String.self, forKey: .name)
        sections = try values.decode([FlowSection].self, forKey: .sections)
        hidden = try values.decodeIfPresent([FieldRef].self, forKey: .hidden) ?? []
    }

    public mutating func move(_ id: String, to section: Int?) {
        if let section, !sections.indices.contains(section) { return }
        guard let ref = (hidden + sections.flatMap(\.fields)).first(where: { $0.id == id }) else { return }
        hidden.removeAll { $0.id == id }
        for i in sections.indices { sections[i].fields.removeAll { $0.id == id } }
        if let section { sections[section].fields.append(ref) } else { hidden.append(ref) }
    }
}

public struct Field: Sendable, Identifiable {
    public var id: String { ref.id }
    public let ref: FieldRef
    public let title: String
    public let group: String
    public let kind: String
    public let original: String
    public let choices: [String]
    public let multiline: Bool
    public let upload: String?
    public let albumAsset: AlbumAsset?
    public let minimum: Double?
    public let maximum: Double?
    public let index: Int

    func encode(_ raw: String) throws -> Any {
        let invalid = FlowError("\(title) 입력값을 확인하세요.")
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        switch kind {
        case "INT", "FLOAT":
            guard let value = Double(trimmed), value.isFinite, value >= (minimum ?? -.infinity),
                  value <= (maximum ?? .infinity) else { throw invalid }
            if kind == "FLOAT" { return value }
            if let number = Int64(trimmed) { return number }
            if let number = UInt64(trimmed) { return number }
            throw invalid
        case "BOOLEAN":
            guard let value = Bool(trimmed) else { throw invalid }
            return value
        default:
            guard choices.isEmpty || choices.contains(raw) || upload != nil else { throw invalid }
            return raw
        }
    }
}

public struct Workflow: Sendable {
    public let path: String
    public let fields: [String: Field]
    public let layout: FlowLayout
    public let registered: Bool
    public let nodes: [FlowNode]
    public var nodeCount: Int { nodes.count }
    public let missing: [String]
    let source: Data
    let schemas: [String: Data]

    public var defaults: [String: String] {
        var values = fields.mapValues(\.original)
        for ref in layout.sections.flatMap(\.fields) + layout.hidden {
            if let value = ref.defaultValue { values[ref.id] = value }
        }
        return values
    }

    init(path: String, source: Data, schemas: [String: Data]) throws {
        self.path = path
        self.source = source
        self.schemas = schemas
        let json = try object(source)
        let compiler = try Compiler(json, schemas: schemas)
        nodes = try compiler.diagram(json)
        guard !nodes.isEmpty else { throw FlowError("워크플로우 노드가 없습니다.") }
        let available = try compiler.form(json)
        fields = Dictionary(uniqueKeysWithValues: available.map { ($0.id, $0) })
        missing = compiler.missing.sorted()
        let extra = json["extra"] as? Object
        let config = extra?["comfyroid"] as? Object
        var layout = FlowLayout()
        registered = config?["appFlow"] != nil
        if let raw = config?["appFlow"] {
            guard raw is Object else { throw FlowError("기존 앱 플로우 설정을 읽을 수 없습니다.") }
            layout = try JSONDecoder().decode(FlowLayout.self, from: JSONSerialization.data(withJSONObject: raw))
        }
        var seen = Set(layout.hidden.map(\.id))
        for i in layout.sections.indices {
            layout.sections[i].fields = layout.sections[i].fields.filter { seen.insert($0.id).inserted }
        }
        var positions: [String: Int] = [:]
        for field in available where seen.insert(field.id).inserted {
            if positions[field.ref.nodeId] == nil {
                positions[field.ref.nodeId] = layout.sections.count
                layout.sections.append(FlowSection(title: field.group))
            }
            if let i = positions[field.ref.nodeId] { layout.sections[i].fields.append(field.ref) }
        }
        self.layout = layout
    }

    func updated(_ layout: FlowLayout) throws -> Data {
        var root = try object(source)
        guard root["extra"] == nil || root["extra"] is Object else { throw ClientError.unexpected }
        var extra = root["extra"] as? Object ?? [:]
        guard extra["comfyroid"] == nil || extra["comfyroid"] is Object else { throw ClientError.unexpected }
        var namespace = extra["comfyroid"] as? Object ?? [:]
        for section in layout.sections where section.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            throw FlowError("섹션 제목을 입력하세요.")
        }
        for ref in layout.sections.flatMap(\.fields) + layout.hidden {
            if let value = ref.defaultValue, let field = fields[ref.id] { _ = try field.encode(value) }
        }
        namespace["appFlow"] = try object(JSONEncoder().encode(layout))
        extra["comfyroid"] = namespace
        root["extra"] = extra
        return try JSONSerialization.data(withJSONObject: root)
    }

    func request(_ changes: [String: String], archiveAlbum: Bool = false, clientID: String = UUID().uuidString) throws -> Data {
        var root = try object(source)
        guard var nodes = root["nodes"] as? [Object] else { throw ClientError.unexpected }
        let values = defaults.merging(changes) { _, new in new }
        for i in nodes.indices {
            let id = text(nodes[i]["id"])
            guard var widgets = nodes[i]["widgets_values"] as? [Any] else { continue }
            for field in fields.values where field.ref.nodeId == id {
                if let value = values[field.id], value != field.original {
                    widgets[field.index] = try field.encode(value)
                }
            }
            nodes[i]["widgets_values"] = widgets
        }
        root["nodes"] = nodes
        var prompt = try Compiler(root, schemas: schemas).prompt(root)
        if archiveAlbum {
            for (id, entry) in prompt {
                guard var node = entry as? Object, node["class_type"] as? String == "HanaMusicAlbum" else { continue }
                node["class_type"] = "ComfyroidAlbum"
                prompt[id] = node
            }
        }
        return try JSONSerialization.data(withJSONObject: [
            "client_id": clientID, "prompt": prompt, "extra_data": ["extra_pnginfo": ["workflow": root]]
        ])
    }
}

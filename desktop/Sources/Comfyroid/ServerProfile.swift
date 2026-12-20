import SwiftUI
import ImageIO
import ComfyClient

@MainActor struct ServerProfile {
    var name: String
    var avatar: Data?

    init(_ address: String?) {
        let defaults = UserDefaults.standard
        name = address.flatMap { defaults.string(forKey: "name/" + $0) } ?? ""
        avatar = address.flatMap { defaults.data(forKey: "avatar/" + $0) }
    }

    func save(_ address: String) {
        UserDefaults.standard.set(name.trimmingCharacters(in: .whitespacesAndNewlines), forKey: "name/" + address)
        UserDefaults.standard.set(avatar, forKey: "avatar/" + address)
    }

    static func remove(_ address: String) {
        for prefix in ["name/", "avatar/"] { UserDefaults.standard.removeObject(forKey: prefix + address) }
    }

    mutating func chooseAvatar() {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.image]
        guard panel.runModal() == .OK, let url = panel.url,
              let source = CGImageSourceCreateWithURL(url as CFURL, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: 128
              ] as CFDictionary) else { return }
        avatar = NSBitmapImageRep(cgImage: image).representation(using: .png, properties: [:])
    }

    @ViewBuilder func icon(_ size: CGFloat) -> some View {
        if let avatar, let image = NSImage(data: avatar) {
            Image(nsImage: image).resizable().scaledToFill().frame(width: size, height: size).clipShape(Circle())
        } else { Image(systemName: "server.rack") }
    }
}

enum MediaFilter: String, CaseIterable {
    case all = "전체", image = "이미지", video = "동영상", audio = "오디오"
    case text = "텍스트", mesh = "3D 모델", other = "기타"

    static func kind(_ item: Item) -> MediaFilter {
        if item.isAudio { return .audio }
        if item.isMovie { return .video }
        if item.isMesh { return .mesh }
        if item.isText { return .text }
        if item.mediaType?.conforms(to: .image) == true { return .image }
        return .other
    }
}

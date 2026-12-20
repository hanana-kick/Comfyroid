// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "Comfyroid",
    platforms: [.macOS(.v14)],
    products: [.executable(name: "Comfyroid", targets: ["Comfyroid"])],
    targets: [
        .target(name: "ComfyClient"),
        .executableTarget(name: "Comfyroid", dependencies: ["ComfyClient"]),
        .testTarget(name: "ComfyClientTests", dependencies: ["ComfyClient"])
    ]
)

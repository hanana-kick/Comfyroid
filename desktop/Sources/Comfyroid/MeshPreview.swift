import SceneKit
import SceneKit.ModelIO
import ModelIO
import SwiftUI

struct MeshPreview: View {
    let url: URL
    @State private var reset = 0
    var body: some View {
        ZStack(alignment: .bottom) {
            SceneView(url: url).id(reset)
            Button("시점 초기화", systemImage: "viewfinder") { reset += 1 }
                .padding(12)
        }
    }
}

private struct SceneView: NSViewRepresentable {
    let url: URL
    func makeNSView(context: Context) -> SCNView {
        let view = SCNView()
        view.backgroundColor = .windowBackgroundColor
        view.autoenablesDefaultLighting = true
        view.allowsCameraControl = true
        view.antialiasingMode = .multisampling4X
        let scene = SCNScene()
        do {
            let model = SCNNode()
            if ["obj","stl","ply"].contains(url.pathExtension.lowercased()) {
                let asset = MDLAsset(url: url)
                for i in 0..<asset.count { model.addChildNode(SCNNode(mdlObject: asset.object(at: i))) }
            } else {
                let loaded = try SCNScene(url: url, options: [.checkConsistency: true, .overrideAssetURLs: true, .assetDirectoryURLs: []])
                for child in loaded.rootNode.childNodes { model.addChildNode(child) }
            }
            let (center, radius) = model.boundingSphere
            guard radius.isFinite && radius > 0 else { throw URLError(.cannotDecodeContentData) }
            model.enumerateChildNodes { node, _ in
                if let geometry = node.geometry {
                    let material = SCNMaterial()
                    material.diffuse.contents = NSColor.systemTeal
                    material.isDoubleSided = true
                    material.lightingModel = .blinn
                    geometry.materials = [material]
                }
            }
            scene.rootNode.addChildNode(model)
            let camera = SCNNode()
            camera.camera = SCNCamera()
            camera.camera?.automaticallyAdjustsZRange = true
            let r = CGFloat(radius)
            camera.position = SCNVector3(center.x + r * 1.4, center.y + r, center.z + r * 2.8)
            camera.look(at: center)
            scene.rootNode.addChildNode(camera)
            view.scene = scene
            view.pointOfView = camera
            view.defaultCameraController.target = center
            view.defaultCameraController.interactionMode = .orbitTurntable
        } catch {
            let label = NSTextField(labelWithString: "이 형식의 3D 모델을 읽을 수 없습니다.")
            label.translatesAutoresizingMaskIntoConstraints = false
            view.addSubview(label)
            NSLayoutConstraint.activate([label.centerXAnchor.constraint(equalTo: view.centerXAnchor),
                                         label.centerYAnchor.constraint(equalTo: view.centerYAnchor)])
        }
        return view
    }
    func updateNSView(_ view: SCNView, context: Context) {}
}

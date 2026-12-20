import AppKit

let target = URL(fileURLWithPath: CommandLine.arguments[1])
for points in [16, 32, 128, 256, 512] {
    for scale in [1, 2] {
        let size = points * scale
        let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: size, pixelsHigh: size,
            bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
            colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
        NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: bitmap)
        NSGraphicsContext.current!.cgContext.scaleBy(x: CGFloat(size)/1024, y: CGFloat(size)/1024)
        let tile = NSBezierPath(roundedRect: NSRect(x: 100, y: 100, width: 824, height: 824), xRadius: 185, yRadius: 185)
        let light = NSColor(srgbRed: 0.09, green: 0.76, blue: 0.67, alpha: 1)
        let dark = NSColor(srgbRed: 0, green: 0.32, blue: 0.34, alpha: 1)
        NSGradient(starting: dark, ending: light)!.draw(in: tile, angle: 70)
        NSColor.white.setFill()
        NSBezierPath(roundedRect: NSRect(x: 238, y: 366, width: 548, height: 374), xRadius: 92, yRadius: 92).fill()
        let tail = NSBezierPath()
        tail.move(to: NSPoint(x: 380, y: 400))
        tail.line(to: NSPoint(x: 380, y: 262))
        tail.line(to: NSPoint(x: 542, y: 400))
        tail.fill()
        dark.setFill()
        for (y,width) in [(580, 228), (472, 146)] {
            NSBezierPath(roundedRect: NSRect(x: 396, y: y, width: width, height: 56), xRadius: 28, yRadius: 28).fill()
        }
        NSGraphicsContext.current = nil
        let file = "icon_\(points)x\(points)" + (scale == 2 ? "@2x" : "") + ".png"
        try bitmap.representation(using: .png, properties: [:])!.write(to: target.appendingPathComponent(file))
    }
}

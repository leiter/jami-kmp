// Makes macos-app/icon/AppIcon.icns from the iOS app icon: the 1024 px square, clipped to the
// macOS rounded square (824 px, 185 px corners, centred on a 1024 canvas, per Apple's grid) with
// the standard soft shadow. Run from the repo root:  swift scripts/make_macos_icon.swift
// Needs only Xcode's command line tools (sips, iconutil). The .icns is committed.
import AppKit
import Foundation

let root = FileManager.default.currentDirectoryPath
let source = "\(root)/ios-app/iosApp/Assets.xcassets/AppIcon.appiconset/icon_1024@1x.png"
let outDir = "\(root)/macos-app/icon"
guard let image = NSImage(contentsOfFile: source) else { fatalError("No icon at \(source)") }

let size = 1024
let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: size, pixelsHigh: size,
                           bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                           colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
NSGraphicsContext.saveGraphicsState()
NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
let body = NSRect(x: 100, y: 100, width: 824, height: 824)
let shape = NSBezierPath(roundedRect: body, xRadius: 185, yRadius: 185)
let shadow = NSShadow()
shadow.shadowColor = NSColor.black.withAlphaComponent(0.3)
shadow.shadowOffset = NSSize(width: 0, height: -10)
shadow.shadowBlurRadius = 20
NSGraphicsContext.saveGraphicsState()
shadow.set()
NSColor.white.setFill()
shape.fill()
NSGraphicsContext.restoreGraphicsState()
shape.addClip()
image.draw(in: body)
NSGraphicsContext.restoreGraphicsState()

let iconset = "\(NSTemporaryDirectory())AppIcon.iconset"
try? FileManager.default.removeItem(atPath: iconset)
try! FileManager.default.createDirectory(atPath: iconset, withIntermediateDirectories: true)
let master = "\(iconset)/icon_512x512@2x.png"
try! rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: master))

func run(_ args: [String]) {
    let p = Process()
    p.executableURL = URL(fileURLWithPath: "/usr/bin/env")
    p.arguments = args
    p.standardOutput = FileHandle.nullDevice
    try! p.run(); p.waitUntilExit()
    precondition(p.terminationStatus == 0, "\(args.joined(separator: " ")) failed")
}
for (name, px) in [("16x16", 16), ("16x16@2x", 32), ("32x32", 32), ("32x32@2x", 64),
                   ("128x128", 128), ("128x128@2x", 256), ("256x256", 256),
                   ("256x256@2x", 512), ("512x512", 512)] {
    run(["sips", "-z", "\(px)", "\(px)", master, "--out", "\(iconset)/icon_\(name).png"])
}
try? FileManager.default.createDirectory(atPath: outDir, withIntermediateDirectories: true)
run(["iconutil", "-c", "icns", iconset, "-o", "\(outDir)/AppIcon.icns"])
print("Wrote \(outDir)/AppIcon.icns")

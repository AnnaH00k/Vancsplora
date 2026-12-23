// Turns the logo into a white shape on transparency, for Android's themed (monochrome) icon.
// Usage: swift mask.swift logo.png out.png  (background #240403, shape #4E2927)
import AppKit
let args = CommandLine.arguments
let rep = NSBitmapImageRep(data: NSImage(contentsOfFile: args[1])!.tiffRepresentation!)!
let w = rep.pixelsWide, h = rep.pixelsHigh
let out = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: w, pixelsHigh: h, bitsPerSample: 8, samplesPerPixel: 4,
                           hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
let bg = 0x24, shape = 0x4E   // red channel tells them apart best
for y in 0..<h { for x in 0..<w {
    let red = Double(rep.colorAt(x: x, y: y)!.usingColorSpace(.sRGB)!.redComponent * 255)
    let a = max(0, min(1, (red - Double(bg)) / Double(shape - bg)))   // edges stay smooth
    out.setColor(NSColor(deviceRed: 1, green: 1, blue: 1, alpha: a), atX: x, y: y)
} }
try! out.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: args[2]))

import Foundation
import Vision
import AppKit
// ocr IMAGE.png [SCALE]: prints the text lines Apple's Vision finds in the picture, after enlarging it (small page text is otherwise missed).
// Test helper for the device round; runs on the dev Mac only.
guard CommandLine.arguments.count > 1, let img = NSImage(contentsOfFile: CommandLine.arguments[1]), let cg0 = img.cgImage(forProposedRect: nil, context: nil, hints: nil) else { exit(2) }
let scale = CommandLine.arguments.count > 2 ? Double(CommandLine.arguments[2]) ?? 2 : 2
let w = Int(Double(cg0.width) * scale), h = Int(Double(cg0.height) * scale)
var cg = cg0
if let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) {
    ctx.interpolationQuality = .high
    ctx.draw(cg0, in: CGRect(x: 0, y: 0, width: w, height: h))
    if let big = ctx.makeImage() { cg = big }
}
let req = VNRecognizeTextRequest()
req.recognitionLevel = .accurate
req.usesLanguageCorrection = false
req.minimumTextHeight = 0.004
try VNImageRequestHandler(cgImage: cg, options: [:]).perform([req])
for o in req.results ?? [] { if let t = o.topCandidates(1).first { print(t.string) } }

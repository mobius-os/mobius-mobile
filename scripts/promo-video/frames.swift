// Saves frames of a video as PNGs named t_<seconds>.png.
// Usage: frames <video> <out-dir> <start> <end> <step>
import AVFoundation
import AppKit
let a = CommandLine.arguments
let asset = AVURLAsset(url: URL(fileURLWithPath: a[1]))
let out = a[2]; let start = Double(a[3])!; let end = Double(a[4])!; let step = Double(a[5])!
let gen = AVAssetImageGenerator(asset: asset)
gen.requestedTimeToleranceBefore = .zero; gen.requestedTimeToleranceAfter = .zero
var t = start
while t <= end + 1e-6 {
  if let img = try? gen.copyCGImage(at: CMTime(seconds: t, preferredTimescale: 600), actualTime: nil) {
    try! NSBitmapImageRep(cgImage: img).representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: String(format: "%@/t_%05.2f.png", out, t)))
  }
  t += step
}

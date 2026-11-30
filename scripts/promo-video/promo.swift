// Renders the portrait promo video from the original pixel-art video; scripts/promo-video/make-video.sh runs it.
// Start card -> the story (at its own size over a blurred copy, with the logo above) -> Mobi lands on the
// phone from the end card -> the end card, with the original soundtrack.
// Writes ProRes (near lossless) into a .mov; cut.swift makes the final, compressed file.
// Usage: promo <source.mp4> <start.png> <icon.png> <out.mov> <landing-assets-dir>
import AVFoundation
import AppKit
import CoreImage

let args = CommandLine.arguments
let src = URL(fileURLWithPath: args[1])
let startCard = CIImage(contentsOf: URL(fileURLWithPath: args[2]))!
let iconImage = NSImage(contentsOfFile: args[3])!
let out = URL(fileURLWithPath: args[4])
let videoOnly = out.deletingLastPathComponent().appendingPathComponent("video-only.mov")

let W = 1080, H = 1920
let fps = 30.0
let startEnd = 1.0, startFadeEnd = 2.0     // start card, then crossfade into the story

// The landing: from landStart the phone rises into the end card's place behind Mobi; Mobi drops onto the
// icon on its screen at landAt, and the story fades into the end card until endAt.
// Assets (made from the original frames): <fx>/bg_NN.png, the story frame with the pixel window and Mobi
// painted out, and <fx>/sprite_NN.png, Mobi cut out of the box at spriteBox, one per frame from
// landStart; plus <fx>/end-bg.png (the end card without the phone) and <fx>/phone.png.
let fx = args[5]
let landStart = 36.4, dropStart = 36.9, landAt = 37.0, endAt = 37.6
let phoneTop = 394.0                   // the phone's top edge on the end card (from the top)
let iconTop = 1084.0                   // the top of the icon on its screen, where Mobi lands
let spriteBox = CGRect(x: 560, y: 180, width: 160, height: 220) // in the story frame, from its top-left
let mobiFeet = 209.0                   // Mobi's feet in the sprite, from its top
func load(_ name: String) -> CIImage { CIImage(contentsOf: URL(fileURLWithPath: "\(fx)/\(name)"))! }
let landFrames = 16
let landBgs = (0..<landFrames).map { load(String(format: "bg_%02d.png", $0)) }
let sprites = (0..<landFrames).map { load(String(format: "sprite_%02d.png", $0)).samplingNearest() }
let endBg = load("end-bg.png")
let phone = load("phone.png")

// The logo band: the app icon with rounded corners and the name, drawn once.
func makeLogo() -> CIImage {
    let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: W, pixelsHigh: H, bitsPerSample: 8,
                               samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                               colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
    let context = NSGraphicsContext(bitmapImageRep: rep)!
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = context
    context.imageInterpolation = .high
    let iconSize: CGFloat = 150
    let font = NSFont.systemFont(ofSize: 76, weight: .heavy)
    let title = NSAttributedString(string: "Möbius", attributes: [.font: font, .foregroundColor: NSColor.white])
    let gap: CGFloat = 32
    let x = (CGFloat(W) - (iconSize + gap + title.size().width)) / 2
    let centerY = CGFloat(H) - 330 // in the band above the story, which starts 600 px from the top
    let iconRect = CGRect(x: x, y: centerY - iconSize / 2, width: iconSize, height: iconSize)
    context.saveGraphicsState() // only the icon is clipped to the rounded corners
    NSBezierPath(roundedRect: iconRect, xRadius: 34, yRadius: 34).addClip()
    iconImage.draw(in: iconRect)
    context.restoreGraphicsState()
    title.draw(at: CGPoint(x: x + iconSize + gap, y: centerY - title.size().height / 2))
    NSGraphicsContext.restoreGraphicsState()
    return CIImage(cgImage: rep.cgImage!)
}
let logo = makeLogo()
let canvas = CGRect(x: 0, y: 0, width: W, height: H)
let black = CIImage(color: .black).cropped(to: canvas)

// The 1280x720 story frame at its own size, cropped to the width and centred, over a blurred copy.
func story(_ frame: CIImage, logoOpacity: Double = 1) -> CIImage {
    let e = frame.extent
    let fill = CGFloat(H) / e.height
    let bg = frame.transformed(by: CGAffineTransform(scaleX: fill, y: fill))
        .transformed(by: CGAffineTransform(translationX: (CGFloat(W) - e.width * fill) / 2, y: 0))
        .clampedToExtent()
        .applyingGaussianBlur(sigma: 40)
        .applyingFilter("CIColorControls", parameters: ["inputBrightness": -0.08, "inputSaturation": 1.2])
        .cropped(to: canvas)
    let top = (CGFloat(H) - e.height) / 2
    let fg = frame.transformed(by: CGAffineTransform(translationX: (CGFloat(W) - e.width) / 2, y: top))
        .cropped(to: CGRect(x: 0, y: top, width: CGFloat(W), height: e.height))
    let fadedLogo = logo.applyingFilter("CIColorMatrix", parameters: ["inputAVector": CIVector(x: 0, y: 0, z: 0, w: logoOpacity)])
    return fadedLogo.composited(over: fg.composited(over: bg))
}

// A card with a slow zoom over its time on screen.
func card(_ image: CIImage, progress: Double) -> CIImage {
    let s = 1 + 0.03 * CGFloat(progress)
    let t = CGAffineTransform(translationX: CGFloat(W) / 2, y: CGFloat(H) / 2)
        .scaledBy(x: s, y: s).translatedBy(x: -CGFloat(W) / 2, y: -CGFloat(H) / 2)
    return image.transformed(by: t).cropped(to: canvas).composited(over: black)
}

func clamp01(_ x: Double) -> Double { max(0, min(1, x)) }

// From a to b; t (0–1) is how far.
func dissolve(_ a: CIImage, _ b: CIImage, _ t: Double, in rect: CGRect = canvas) -> CIImage {
    a.applyingFilter("CIDissolveTransition", parameters: ["inputTargetImage": b, "inputTime": clamp01(t)])
        .cropped(to: rect)
}

func compose(_ frame: CIImage, at t: Double) -> CIImage {
    if t < startEnd { return card(startCard, progress: t / startFadeEnd) }
    if t < startFadeEnd {
        return dissolve(card(startCard, progress: t / startFadeEnd), story(frame), (t - startEnd) / (startFadeEnd - startEnd))
    }
    if t < landStart { return story(frame) }
    return landing(at: t)
}

func landing(at t: Double) -> CIImage {
    let index = min(landFrames - 1, max(0, Int(((t - landStart) * fps).rounded())))
    // Background: the cleaned story frame (frozen once Mobi starts to drop), fading into the end card's.
    // The logo leaves while the phone rises, so it never overlaps the end card's captions.
    let storyBg = story(landBgs[index], logoOpacity: 1 - clamp01((t - landStart) / 0.4))
    let fade = clamp01((t - dropStart) / (endAt - dropStart))
    let base = t < endAt ? dissolve(storyBg, endBg, fade) : endBg

    // The phone (a full-canvas layer) rises from below the frame into its place on the end card, easing out.
    let rise = 1 - pow(1 - clamp01((t - landStart) / (landAt - landStart)), 3)
    let lift = (Double(H) - phoneTop) * (1 - rise)
    var image = phone.transformed(by: CGAffineTransform(translationX: 0, y: -lift)).cropped(to: canvas)
        .composited(over: base)

    // Mobi: in the story's place (x - 100, y + 600) until the drop, then falls onto the icon and squashes.
    let spriteX = spriteBox.minX - 100, spriteY = spriteBox.minY + 600
    let spriteHeight = spriteBox.height
    var mobi = sprites[index]
    var y = spriteY
    if t >= dropStart {
        let drop = clamp01((t - dropStart) / (landAt - dropStart))
        y = spriteY + (iconTop - (spriteY + mobiFeet)) * drop * drop
    }
    if t >= landAt {
        // A quick squash and stretch on landing, anchored at the feet.
        let q = clamp01((t - landAt) / 0.18)
        let squash = 1 - 0.18 * sin(Double.pi * q) * (1 - q)
        let stretch = 1 + 0.12 * sin(Double.pi * q) * (1 - q)
        let feetX = spriteBox.width / 2, feetY = spriteHeight - mobiFeet // in CI coordinates, from the bottom-left
        mobi = mobi.transformed(by: CGAffineTransform(translationX: feetX, y: feetY)
            .scaledBy(x: stretch, y: squash).translatedBy(x: -feetX, y: -feetY))
    }
    let placed = mobi.transformed(by: CGAffineTransform(translationX: spriteX, y: Double(H) - y - spriteHeight))
    image = placed.composited(over: image)
    return image.cropped(to: canvas)
}

// Video pass.
let asset = AVURLAsset(url: src)
let track = asset.tracks(withMediaType: .video)[0]
let reader = try! AVAssetReader(asset: asset)
let readerOut = AVAssetReaderTrackOutput(track: track, outputSettings: [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA])
reader.add(readerOut)
try? FileManager.default.removeItem(at: videoOnly)
let writer = try! AVAssetWriter(outputURL: videoOnly, fileType: .mov)
let input = AVAssetWriterInput(mediaType: .video, outputSettings: [
    AVVideoCodecKey: AVVideoCodecType.proRes422, AVVideoWidthKey: W, AVVideoHeightKey: H,
])
input.expectsMediaDataInRealTime = false
let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
    kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA, kCVPixelBufferWidthKey as String: W, kCVPixelBufferHeightKey as String: H,
])
writer.add(input)
reader.startReading()
writer.startWriting()
writer.startSession(atSourceTime: .zero)
let ctx = CIContext(options: [.workingColorSpace: CGColorSpace(name: CGColorSpace.sRGB)!])
// Leaving the planet: in the original the planet pops in at planetAppears, after the atmosphere has faded
// to black. Instead, its frames (planetAppears–planetEnd) are slowed to start at planetFrom and fade in
// over the atmosphere until planetFadeEnd; Mobi and the caption are in the same place in both.
let planetFrom = 5.8, planetFadeEnd = 6.3, planetAppears = 6.4, planetEnd = 8.1
let stills = AVAssetImageGenerator(asset: asset)
stills.requestedTimeToleranceBefore = .zero
stills.requestedTimeToleranceAfter = .zero
func sourceFrame(at t: Double, _ frame: CIImage) -> CIImage {
    guard t >= planetFrom && t < planetEnd else { return frame }
    let u = planetAppears + (t - planetFrom) * (planetEnd - planetAppears) / (planetEnd - planetFrom)
    let planet = CIImage(cgImage: try! stills.copyCGImage(at: CMTime(seconds: u, preferredTimescale: 600), actualTime: nil))
    if t >= planetFadeEnd { return planet }
    return dissolve(frame, planet, (t - planetFrom) / (planetFadeEnd - planetFrom), in: frame.extent)
}

var count = 0
while let sample = readerOut.copyNextSampleBuffer() {
    guard let pb = CMSampleBufferGetImageBuffer(sample) else { continue }
    let pts = CMSampleBufferGetPresentationTimeStamp(sample)
    let t = CMTimeGetSeconds(pts)
    let image = compose(sourceFrame(at: t, CIImage(cvPixelBuffer: pb)), at: t)
    while !input.isReadyForMoreMediaData { usleep(2000) }
    var outBuffer: CVPixelBuffer?
    CVPixelBufferPoolCreatePixelBuffer(nil, adaptor.pixelBufferPool!, &outBuffer)
    ctx.render(image, to: outBuffer!, bounds: canvas, colorSpace: CGColorSpace(name: CGColorSpace.sRGB)!)
    adaptor.append(outBuffer!, withPresentationTime: pts)
    count += 1
}
input.markAsFinished()
let done = DispatchSemaphore(value: 0)
writer.finishWriting { done.signal() }
done.wait()
guard writer.status == .completed else { fatalError("render: \(String(describing: writer.error))") }
print("video frames", count)

// Mux with the original soundtrack.
let comp = AVMutableComposition()
let vAsset = AVURLAsset(url: videoOnly)
let vRange = CMTimeRange(start: .zero, duration: vAsset.duration)
try! comp.addMutableTrack(withMediaType: .video, preferredTrackID: kCMPersistentTrackID_Invalid)!
    .insertTimeRange(vRange, of: vAsset.tracks(withMediaType: .video)[0], at: .zero)
if let audio = asset.tracks(withMediaType: .audio).first {
    try! comp.addMutableTrack(withMediaType: .audio, preferredTrackID: kCMPersistentTrackID_Invalid)!
        .insertTimeRange(CMTimeRange(start: .zero, duration: min(asset.duration, vAsset.duration)), of: audio, at: .zero)
}
try? FileManager.default.removeItem(at: out)
let export = AVAssetExportSession(asset: comp, presetName: AVAssetExportPresetPassthrough)!
export.outputURL = out
export.outputFileType = .mov
export.exportAsynchronously { done.signal() }
done.wait()
try? FileManager.default.removeItem(at: videoOnly)
guard export.status == .completed else { fatalError("adding the sound: \(String(describing: export.error))") }

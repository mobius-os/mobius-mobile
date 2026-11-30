// Edits the promo video's sound and length, and encodes the final file:
// - Fades the sound in from <from> to <to>, to soften a scene's sound that starts abruptly.
// - Removes <a>–<b>, fading the sound out and in around the cut.
// - Writes H.264 at <bitrate> bits per second, with AAC sound.
// Usage: cut <in.mov> <out.mp4> <bitrate> <a> <b> [<from> <to>]
import AVFoundation

let args = CommandLine.arguments
let asset = AVURLAsset(url: URL(fileURLWithPath: args[1]))
let out = URL(fileURLWithPath: args[2])
let bitrate = Int(args[3])!
func time(_ s: Double) -> CMTime { CMTime(seconds: s, preferredTimescale: 600) }
func range(_ from: Double, _ to: Double) -> CMTimeRange { CMTimeRange(start: time(from), end: time(to)) }
let a = Double(args[4])!, b = Double(args[5])!
let fadeIn = args.count >= 8 ? (from: Double(args[6])!, to: Double(args[7])!) : nil

let comp = AVMutableComposition()
try! comp.insertTimeRange(CMTimeRange(start: .zero, duration: asset.duration), of: asset, at: .zero)
let music = comp.tracks(withMediaType: .audio)[0]
var params: [AVMutableAudioMixInputParameters] = []
let main = AVMutableAudioMixInputParameters(track: music)
params.append(main)

if let fadeIn {
    // Starts where the sound before it has already faded out, so the drop to 0 isn't heard.
    main.setVolumeRamp(fromStartVolume: 0, toEndVolume: 1, timeRange: range(fadeIn.from, fadeIn.to))
}

// The cut, with the sound fading out before it and back in after it. The mix's times are on the edited
// timeline, where what followed <b> now starts at <a>.
let fade = 0.3
main.setVolumeRamp(fromStartVolume: 1, toEndVolume: 0, timeRange: range(a - fade, a))
main.setVolumeRamp(fromStartVolume: 0, toEndVolume: 1, timeRange: range(a, a + fade))
comp.removeTimeRange(range(a, b))

let mix = AVMutableAudioMix()
mix.inputParameters = params

// The final encode, the only lossy one (the input is ProRes): H.264 at <bitrate> and AAC.
// Pixel art on flat colours needs few bits; the export presets would pick several times more.
let reader = try! AVAssetReader(asset: comp)
let videoOut = AVAssetReaderTrackOutput(track: comp.tracks(withMediaType: .video)[0], outputSettings: [
    kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
])
let audioOut = AVAssetReaderAudioMixOutput(audioTracks: comp.tracks(withMediaType: .audio), audioSettings: [
    AVFormatIDKey: kAudioFormatLinearPCM,
])
audioOut.audioMix = mix
reader.add(videoOut)
reader.add(audioOut)

try? FileManager.default.removeItem(at: out)
let writer = try! AVAssetWriter(outputURL: out, fileType: .mp4)
let size = comp.tracks(withMediaType: .video)[0].naturalSize
let videoIn = AVAssetWriterInput(mediaType: .video, outputSettings: [
    AVVideoCodecKey: AVVideoCodecType.h264,
    AVVideoWidthKey: size.width,
    AVVideoHeightKey: size.height,
    AVVideoCompressionPropertiesKey: [
        AVVideoAverageBitRateKey: bitrate,
        AVVideoProfileLevelKey: AVVideoProfileLevelH264HighAutoLevel,
        AVVideoMaxKeyFrameIntervalKey: 60,
    ],
])
let audioIn = AVAssetWriterInput(mediaType: .audio, outputSettings: [
    AVFormatIDKey: kAudioFormatMPEG4AAC,
    AVSampleRateKey: 44_100,
    AVNumberOfChannelsKey: 2,
    AVEncoderBitRateKey: 128_000,
])
videoIn.expectsMediaDataInRealTime = false
audioIn.expectsMediaDataInRealTime = false
writer.add(videoIn)
writer.add(audioIn)
reader.startReading()
writer.startWriting()
writer.startSession(atSourceTime: .zero)

// Feeds both tracks as each input asks for more, so they stay interleaved.
let group = DispatchGroup()
for (output, input, name) in [(videoOut as AVAssetReaderOutput, videoIn, "video"), (audioOut, audioIn, "audio")] {
    group.enter()
    input.requestMediaDataWhenReady(on: DispatchQueue(label: name)) {
        while input.isReadyForMoreMediaData {
            guard let sample = output.copyNextSampleBuffer() else {
                input.markAsFinished()
                group.leave()
                return
            }
            input.append(sample)
        }
    }
}
group.wait()
let done = DispatchSemaphore(value: 0)
writer.finishWriting { done.signal() }
done.wait()
guard reader.status == .completed, writer.status == .completed else {
    fatalError("encode: \(String(describing: reader.error ?? writer.error))")
}
print("export ok")

# Promo video

`make-video.sh` builds `build/promo/mobius-promo.mp4` (git-ignored; 1080×1920, about 28 s, with sound) from the
original pixel-art video `assets/Mobi.mp4`, with the current app visuals:

- 0–2 s: the start screen card (`assets/start-card.png`), fading into the story.
- The story at its own size, cut about 100 px on each side, over a blurred copy of itself, with the app
  icon and "Möbius" above it.
- Leaving the planet: the original's planet pops in at 6.4 s; its part (6.4–8.1 s) is slowed to start at
  5.8 s instead and fades in over the atmosphere, so it's already there and sinking as Mobi rises.
- The ending: instead of the story's desktop window, the phone from the end card rises from the bottom,
  Mobi lands on the icon on its screen, and the story fades into the end card (`assets/end-card.png`).
- The original soundtrack; the "Bugs." and "New user" scenes (21.5–33.0 s) are cut out, with the
  music fading out and in around the cut.
- Between flying up and the ship, the ship scene's sound starts at full volume (7.9 s) before the
  picture changes (8.3 s); it fades in over that time instead.

```sh
scripts/promo-video/make-video.sh [out.mp4]
```

Needs ImageMagick (`brew install imagemagick`) and the Xcode command line tools. It uses AVFoundation and
Core Image through small Swift programs instead of ffmpeg:

- `frames.swift` — saves frames of a video as PNGs (`<video> <dir> <start> <end> <step>`).
- `promo.swift` — renders the video (the cards, the story layout, the landing, the soundtrack) as ProRes,
  so nothing is lost before the final encode.
- `cut.swift` — fades the ship scene's sound in, removes a time range, fades the sound around the cut, and
  writes the final H.264 file at `VIDEO_BITRATE` (1.2 Mbit/s, about 4.4 MB; frames measure 40–50 dB PSNR
  against an 8 Mbit/s encode, so it looks the same) with 128 kbit/s AAC sound.

The timings (when the landing starts, where the cut is) and positions (Mobi's box, the window, the
phone's outline, the icon's top edge) are measured on `assets/Mobi.mp4` and the two cards. They are at
the top of `promo.swift` and `make-video.sh`; check them when either changes.

## The cards

- `start-card.png` is the Android store screenshot `1_start.png`
  (`fastlane/metadata/android/en-US/images/phoneScreenshots/`).
- `end-card.png` shows `home-capture.png`, the workspace's "What's on your mind?" screen captured on the
  emulator (status and navigation bars cropped, the keyboard's toolbar painted over), in the store
  screenshot frame. To make it again: put the capture at
  `shared/src/androidHostTest/resources/store/android_workspace_home.png`, add
  `StoreShot("7_home", "Just ask", "And the work gets done") { WebCapture("workspace_home.png") }` to
  `Shots` in `StoreScreenshots.kt`, run
  `./gradlew :shared:recordRoborazziAndroidHostTest --tests "you.mobius.app.StoreScreenshots"`, copy
  `shared/build/store-screenshots/android_7_home.png` here, and take the shot and the capture out again
  (they aren't store screenshots).

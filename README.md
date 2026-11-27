# Cera

A voice recorder for Android that transcribes on the phone. Made for lectures, interviews and
everyday notes, with privacy first: **Cera has no internet permission**, so nothing you record ever
leaves your phone.

## Features

- **Recording**: lecture, interview or "other", 48 kHz audio, pause and resume, notes while recording,
  choice of microphone (USB and Bluetooth too). Compressed to Opus or AAC afterwards.
- **Transcription on the phone** with [Parakeet TDT 0.6B v3](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3)
  (25 European languages, detected automatically), live or after recording. Optional
  [Silero VAD](https://github.com/snakers4/silero-vad) to find sentences even with background noise.
  A system speech recognition service can be used for live transcription instead.
- **Speakers**: lecturer and questions in lectures (the app learns the lecturer's voice), people in interviews,
  with manual corrections the app learns from.
- **Playback**: accurate waveform (average volume and peaks), speed ×0.5–×3, tap a sentence to hear it,
  background playback with lock-screen controls.
- **Audio editing**: cut, keep, split, shorten silences, effects (noise reduction, compressor, voice filter…).
  The original is never touched and the last edit can be undone.
- **Organizing**: folders, favorites, search in titles, transcripts and notes, trash that keeps the text.
- **Import and export**: audio and video files (the audio is extracted), sharing from other apps,
  export to Opus, M4A or WAV with the transcript inside the file.
- Material 3 Expressive design, Material You colors, English and Italian, TalkBack support.

## Install

1. Download the APK from the [latest release](https://github.com/ilka-ctrl/cera/releases/latest) and install it.
2. To transcribe on the phone, download `cera-models-vN.zip` from the same page (about 650 MB, better on Wi-Fi),
   then in Cera go to **Settings › Models on the phone › Import the pack** (the first-run setup shows the same steps).

The models are a separate download to keep the app small. Cera never downloads anything itself:
you download the pack with your browser and Cera only opens it.

## Build

Requirements: Android Studio, JDK 17.

1. Put the sherpa-onnx Android library (`sherpa-onnx-<version>.aar`, from the
   [sherpa-onnx releases](https://github.com/k2-fsa/sherpa-onnx/releases)) in `app/libs/`.
2. Build the **pubblicaDebug** or **pubblicaRelease** variant.
3. Optional: `./scripts/download-models.sh` puts the models inside the APK ("complete" build),
   so there's nothing to import.

`./scripts/make-model-pack.sh` builds the model pack published in the releases, from the official sources.

## Privacy and security

- No internet permission, no analytics, no ads.
- No cloud backup or device transfer of the app data.
- Hardware memory tagging (MTE) requested on supported devices (Pixel 8 and later).
- The optional debug log contains only technical information (never audio or text) and stays on the phone
  until you share it.

Please record people only with their consent.

## License

Cera is free software under the [GNU General Public License v3.0](LICENSE).
The models have their own licenses: see [NOTICE](NOTICE).

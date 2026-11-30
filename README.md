<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/assets/banner-dark.svg">
    <img alt="Cera. Record and transcribe on your phone. Nothing ever leaves it." src=".github/assets/banner-light.svg" width="100%">
  </picture>

  <h3>A voice recorder for Android that transcribes on your phone, with no internet permission at all.</h3>

  <p>
  <a href="https://github.com/ilka-ctrl/cera/releases/latest"><picture><source media="(prefers-color-scheme: dark)" srcset=".github/assets/get-github-dark.svg"><img alt="Get it on GitHub" src=".github/assets/get-github-light.svg" height="76"></picture></a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/ilka-ctrl/cera/"><picture><source media="(prefers-color-scheme: dark)" srcset=".github/assets/get-obtainium-dark.svg"><img alt="Get it on Obtainium" src=".github/assets/get-obtainium-light.svg" height="76"></picture></a>
  <a href="https://rookieenough.github.io/Orion-Data/app/?id=cera"><picture><source media="(prefers-color-scheme: dark)" srcset=".github/assets/get-orion-dark.svg"><img alt="Get it on Orion Store" src=".github/assets/get-orion-light.svg" height="76"></picture></a>
  </p>
  <p>
    <a href="https://github.com/ilka-ctrl/cera/releases"><img alt="Downloads" src="https://img.shields.io/github/downloads/ilka-ctrl/cera/total?style=for-the-badge&label=downloads&labelColor=8C1D18&color=FFB4AB"></a>
  </p>
  <p>
    Cera records lectures, interviews and notes, and turns them into searchable text with
    Parakeet, a speech recognition model that runs entirely on your phone.<br>
    No accounts, no cloud, no tracking: the app can't even reach the internet.
  </p>

  <p>
    <i>Optional:</i> live transcription can also use a speech recognition service installed on the phone,
    such as Google's. The setup asks which one you prefer; if you pick Google, that service receives your audio.
  </p>

  <p>
    <a href="https://github.com/ilka-ctrl/cera/releases/latest"><b>Download APK</b></a> ·
    <a href="#install"><b>Install</b></a> ·
    <a href="#features"><b>Features</b></a> ·
    <a href="#build"><b>Build</b></a>
  </p>
</div>

---

## Why Cera?

Recorders that transcribe usually send your audio to a server, or only work on some phones.
Open-source recorders keep your audio private, but leave you with hours of sound you can't search.

Cera gives you both. It records, transcribes in 25 European languages, tells speakers apart and
lets you edit the audio, all on the phone. Cera doesn't have the internet permission:
Android itself guarantees that your recordings stay with you.

If you want, live transcription can also use a speech recognition service already on your phone,
such as Google's. This is entirely optional: the first-run setup asks which one you prefer, and Cera works fully without it.
If you pick Google, Cera explains the privacy risks before turning it on. Keep in mind that the service then receives your audio and may send it to its servers, so it's a privacy trade-off.

---

## Features

### Recording
- Three kinds of recording: **lecture**, **interview** and **other**, each with the right quality and processing
- **Your own recording modes**: name, icon and options (live or later transcription, speakers, raw audio, noise reduction)
- 48 kHz audio, compressed to Opus or AAC afterwards (about 10–15 MB per hour)
- Pause and resume, change title and folder while recording, keep recording with the screen off
- Notes during the recording, and a quick mark from the notification
- **Widget** for the home screen and the lock screen: start a recording, see the time and the waveform, add a mark, pause, stop
- **Crash protection**: the audio is saved while you record; if the app or the phone shuts down suddenly, the recording is recovered at the next start
- Choice of microphone, including USB and Bluetooth ones

<a id="transcription"></a>
### Transcription
- **Parakeet TDT 0.6B v3** on the phone: 25 European languages, detected automatically
- Live while recording, or at the end, or later for imported files
- **Silero VAD** finds where sentences start and end, even with background noise
- Optional: a system speech recognition service (for example Google's) for live transcription, with a privacy warning
- Transcript history: transcribe again and go back to any previous version
- Tap a sentence to hear it; searched words are highlighted

### Speakers
- **Lecture mode**: lecturer and questions told apart, and the app learns the lecturer's voice lecture after lecture
- **Interviews**: the number of people detected automatically or set by you
- Correct a speaker by hand and the app learns from it

### Playback
- Accurate waveform: average volume and peaks, real silence, clipping
- Speed from ×0.5 to ×3, ±10 seconds, volume boost for quiet lectures
- Background playback with lock-screen and headphone controls

### Audio editing
- Cut, keep only a part, split in two, shorten long silences, export only the selected part
- Clean up: noise reduction (with a model or a noise profile), pen-noise removal, high-pass filter, **de-esser**, **reverb reduction**
- Volume: compressor, normalize, volume in dB (with a warning if it gets too loud), voice equalizer, **even volume** between near and far voices, **fade in and out**
- **Edit history**: undo up to the last 5 edits
- Reorder or hide the tools you don't use
- The original is never touched; transcript, notes and speakers follow the cuts

### Library
- Folders with emoji and Material 3 Expressive shapes, favorites
- Search in titles, transcripts and notes, ignoring accents and capitals
- Trash that erases the audio but keeps title, transcript and notes
- Duplicate and merge recordings
- The app's folder is visible, read-only, in the Files app

### Import and export
- Import audio and video files (the audio is extracted), share them from other apps, or "Open with" Cera
- Export to Opus, M4A or WAV with title, date and transcript written inside the file
- Choose which version to export: original, edited or noise-free
- **Same volume as in Cera**: quiet recordings are raised like during playback, so they sound the same in other apps
- Split the export into parts at your notes, or export just a selection from the editor

### Appearance and accessibility
- Material 3 Expressive, Material You colors or a palette of your choice, pure black dark theme
- A short opening animation (the logo is a wax seal), which can be turned off
- Swipe a custom mode left to delete it, right to change its settings
- English and Italian
- TalkBack support: waveforms work as seek bars, actions are described, headings and live announcements

---

## Screenshots

<div align="center">
  <table>
    <tr>
      <td align="center"><b>Recordings</b><br><img src=".github/assets/screenshots/recordings.png" width="240"></td>
      <td align="center"><b>Live transcription</b><br><img src=".github/assets/screenshots/recording.png" width="240"></td>
      <td align="center"><b>Transcript</b><br><img src=".github/assets/screenshots/transcript.png" width="240"></td>
    </tr>
  </table>
  <details>
    <summary><b>More screenshots</b></summary>
    <table>
      <tr>
        <td align="center"><b>Audio editing</b><br><img src=".github/assets/screenshots/editing.png" width="240"></td>
        <td align="center"><b>Folders</b><br><img src=".github/assets/screenshots/folders.png" width="240"></td>
        <td align="center"><b>Settings</b><br><img src=".github/assets/screenshots/settings.png" width="240"></td>
      </tr>
    </table>
  </details>
</div>

---

<a id="install"></a>
## Download

<div align="center">
  <a href="https://github.com/ilka-ctrl/cera/releases/latest"><picture><source media="(prefers-color-scheme: dark)" srcset=".github/assets/get-github-dark.svg"><img alt="Get it on GitHub" src=".github/assets/get-github-light.svg" height="76"></picture></a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/ilka-ctrl/cera/"><picture><source media="(prefers-color-scheme: dark)" srcset=".github/assets/get-obtainium-dark.svg"><img alt="Get it on Obtainium" src=".github/assets/get-obtainium-light.svg" height="76"></picture></a>
  <a href="https://rookieenough.github.io/Orion-Data/app/?id=cera"><picture><source media="(prefers-color-scheme: dark)" srcset=".github/assets/get-orion-dark.svg"><img alt="Get it on Orion Store" src=".github/assets/get-orion-light.svg" height="76"></picture></a>
</div>

#### Which files do I need?

| File | Where | Size |
| :--- | :--- | :--- |
| `app-pubblica-release.apk` | The app, in [every release](https://github.com/ilka-ctrl/cera/releases/latest) | ~50 MB |
| `cera-models-v1.zip` | The model pack (Parakeet, noise reduction, speakers), in the [Models release](https://github.com/ilka-ctrl/cera/releases/tag/models-v1) | ~670 MB |

1. Install the APK.
2. To transcribe on the phone, download the [model pack](https://github.com/ilka-ctrl/cera/releases/tag/models-v1) once (better on Wi-Fi),
   then in Cera open **Settings › Models on the phone › Import the pack**. The first-run setup shows the same steps
   and its button opens the right page.

The models are a separate download to keep the app small: when you update Cera, you only download the new APK.
The model pack changes rarely; if a release needs a new one, its notes will say so.
Cera never downloads anything itself: your browser does, and Cera only opens the file.
The SHA-256 of every file is in the release notes.

### Requirements
**Android 13 or newer**, 64-bit (`arm64-v8a`). About 1 GB of free space with the models.
Hardware memory tagging (MTE) is used on the phones that have it (Pixel 8 and newer).

<a id="cert"></a>
### Verifying authenticity
To make sure the APK comes from this project and wasn't modified, check its signing certificate
with [AppVerifier](https://github.com/soupslurpr/AppVerifier).

**Package name:** `io.github.ilka_ctrl.cera`

**Release certificate SHA-256 fingerprint:**
```
10:DA:BF:EE:20:4C:32:C2:B8:C0:88:72:55:8E:A2:86:3B:01:22:41:28:2B:9C:CB:D1:83:3C:AB:4F:88:C4:8A
```

For AppVerifier, copy this:
```
io.github.ilka_ctrl.cera
10:DA:BF:EE:20:4C:32:C2:B8:C0:88:72:55:8E:A2:86:3B:01:22:41:28:2B:9C:CB:D1:83:3C:AB:4F:88:C4:8A
```

---

<a id="privacy"></a>
## Privacy

- **No internet permission.** Cera can't send anything anywhere, and Android enforces it.
- No accounts, ads, analytics or trackers.
- No cloud backup and no transfer of the app's data to other devices.
- The optional debug log contains only technical information (never audio or text) and stays on the phone until you share it.
- If you choose a system speech recognition service for live transcription (for example Google's), that service receives the audio: Cera warns you before you turn it on.

Please record people only with their consent.

---

<a id="build"></a>
## Build

Requirements: Android Studio, JDK 17.

1. Put the sherpa-onnx Android library (`sherpa-onnx-<version>.aar`, from the
   [sherpa-onnx releases](https://github.com/k2-fsa/sherpa-onnx/releases)) in `app/libs/`.
2. Build the **pubblicaRelease** (or **pubblicaDebug**) variant.
3. Optional: `./scripts/download-models.sh` puts the models inside the APK, so there's nothing to import.

`./scripts/make-model-pack.sh` builds the model pack published in the releases, from the official sources.

---

## 🙏 Acknowledgments

*   **[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx):** the engine that runs every model on the phone.
*   **[NVIDIA Parakeet](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3):** the speech recognition model (CC BY 4.0).
*   **[Silero VAD](https://github.com/snakers4/silero-vad):** voice activity detection.
*   **[GTCRN](https://github.com/Xiaobin-Rong/gtcrn):** noise reduction.
*   **[3D-Speaker](https://github.com/modelscope/3D-Speaker):** speaker recognition.
*   **[Material Design 3](https://m3.material.io/):** the design system.

Licenses of the models and libraries are in [NOTICE](NOTICE).

---

## 🕯️ Why "Cera"?

*Cera* is Latin for **wax**, and wax is how people recorded things for a long time.

The Romans took notes on **wax tablets** (*tabulae ceratae*): a thin layer of wax in a wooden frame,
written on with a stylus and smoothed out to start again. Students used them in class, much like you might use Cera in a lecture.

Centuries later, wax was also where recorded sound first found a home: after the tin foil of the very first phonograph (1877),
**wax cylinders** became the standard way to record voices, and the first recordings that people could actually keep.

The app's icon is a wax seal: what you record stays sealed on your phone.

---

## 📄 License

**Cera** is free software: you can use, study, share and improve it.
It is distributed under the **[GNU General Public License v3](LICENSE)**.

**Copyright © 2026 ilka-ctrl**

> **For developers:** any app that uses Cera's source code must also be released as open source under the GPLv3.

---

## 🤖 Use of AI

AI tools were used in the development of Cera, to help write code and texts.
Every change was reviewed and tested on a real phone before being published.

---

<div align="center">
  <sub>Trying to make the internet a more friendly place</sub>
</div>

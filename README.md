<div align="center">

<img src="branding/icon/icon-512.png" width="128" alt="Lomio logo">

# Lomio

**Chat with AI models that run on your phone. No account, no analytics, no cloud.**

[![Latest release](https://img.shields.io/github/v/release/FerraStack/lomio)](https://github.com/FerraStack/lomio/releases/latest)
[![License](https://img.shields.io/github/license/FerraStack/lomio)](LICENSE)
[![CI](https://github.com/FerraStack/lomio/actions/workflows/ci.yml/badge.svg)](https://github.com/FerraStack/lomio/actions/workflows/ci.yml)
[![Reproducible build](https://github.com/FerraStack/lomio/actions/workflows/reproducible.yml/badge.svg)](https://github.com/FerraStack/lomio/actions/workflows/reproducible.yml)

<a href="https://github.com/FerraStack/lomio/releases/latest"><img src="https://img.shields.io/badge/Download-latest%20APK-FF5A2B?style=for-the-badge&logo=android&logoColor=white" height="48" alt="Download the latest APK"></a>

Android 9 or newer · 64-bit ARM (arm64-v8a) · free and open source (Apache-2.0)

<img src="docs/screenshots/chat-light.png" width="200" alt="A chat with highlighted code, light theme">
<img src="docs/screenshots/vision-dark.png" width="200" alt="Asking a vision model about a picture, dark theme">
<img src="docs/screenshots/models-dark.png" width="200" alt="Coding models and their memory requirements">
<img src="docs/screenshots/search-light.png" width="200" alt="Searching Hugging Face for GGUF models">

<sub>Screenshots from the app's screenshot tests, with sample chats and models.</sub>

</div>

## Download

### ⬇️ [Get the latest release](https://github.com/FerraStack/lomio/releases/latest)

**On a phone, download `lomio-<version>-arm64-v8a.apk`.** It needs a **64-bit ARM (arm64-v8a)** device
with **Android 9 or newer**. It is the only APK in a release (there is no x86_64 build for emulators or
Chromebooks); the other file, `SHA256SUMS`, holds its checksum.

### Install

1. On your phone, open the [latest release](https://github.com/FerraStack/lomio/releases/latest) and download `lomio-<version>-arm64-v8a.apk`.
2. Open the downloaded file. If Android asks, allow your browser or file manager to
   **install unknown apps**, then go back.
3. Tap **Install**, then **Open**.

Then pick a model: Lomio suggests a starter model for your phone's memory. Models are large
downloads, so Wi-Fi helps.

### Update

To update, install the new APK over the old one. If Android says the package conflicts with an
existing one, you have a non-release (development) build installed — uninstall it first; in-app
data is lost.

### Verify your download

Each release carries a `SHA256SUMS` file next to the APK. With both in one folder:

```sh
sha256sum --check --ignore-missing SHA256SUMS
```

To check who signed it, run `apksigner verify --print-certs` on the APK (from the Android SDK
build tools). The certificate SHA-256 digest of the current release is:

```
c446124ae30802f97a63b9f81c9396ff11118328263f2e918a728018ab1c2572
```

## About

Chat with local language models on your Android phone. Lomio is a clean "ChatGPT for local
models": download GGUF models from Hugging Face (or import your own), chat with streaming
replies, keep your history on the device. No account, no analytics, no cloud.

Lomio is an independent Kotlin and Compose app inspired by the chat and model library
in [PocketPal AI](https://github.com/a-ghorbani/pocketpal-ai) by Asghar Ghorbani and contributors.
The two projects have separate codebases and maintainers. See **About** for credits and licenses.

<details>
<summary><b>More screenshots</b></summary>

| Chat & code | Markdown tables | Vision | Models |
|---|---|---|---|
| <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="200" alt="Chat with code and reasoning"> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="200" alt="Chat with Markdown tables"> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="200" alt="Vision chat with image attachment"> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="200" alt="Models screen"> |

| Hugging Face | Model settings | Storage | Settings |
|---|---|---|---|
| <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width="200" alt="Hugging Face GGUF files"> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6.png" width="200" alt="Per-model settings"> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/7.png" width="200" alt="Storage screen"> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/8.png" width="200" alt="Settings screen"> |

</details>

## Features

- First run: three short screens: what Lomio is, a starter model picked for the phone's RAM, and
  its download, then straight into the first chat.
- Chat: streaming Markdown with highlighted code blocks and a Copy button, a collapsible
  reasoning block for thinking models, Stop, Regenerate, edit-and-resend, and per-chat system
  prompts.
- Share into Lomio: share text, a link or one image from any app, or select text and choose
  *Ask Lomio*. A new chat opens with it as a draft (never sent for you) and Summarize /
  Translate / Explain chips; with no model yet, the draft waits while you pick one (it also
  survives first-run onboarding, a rotation and the system recreating the app). Each share is a
  draft of its own, and opening an existing chat shows none of it. Shared text is untrusted:
  control characters are dropped, it's cut to about 6 KB (about 2,400 tokens) with a status line
  above the draft, and only `content://` images are accepted, copied only if the provider says the
  file is an image, at most 25 MB of encoded data and 16,384 px a side.
- History: a drawer with date-grouped chats, full-text search, pin, rename and delete.
- Export chats as Markdown (readable) or JSON (everything, importable) through the system file
  picker, per chat or all at once; import JSON exports.
- Models:
  - Hugging Face search and one-tap starter models.
  - Split GGUF models (`name-00001-of-0000N.gguf`) show as one entry. Every part downloads,
    each resumable and checked on its own, and the model loads through the first part. The
    Storage screen counts it as one model.
  - Downloads pinned to a commit, resumable with `If-Range`, checked against the file's sha256,
    and retried on flaky networks; storage is checked first. At most two run at once, the rest
    wait as Queued. On Android 14+ they run as user-initiated data transfer jobs (no 6 h
    dataSync cap); older versions use a WorkManager foreground job.
  - The Hugging Face token is stored encrypted (AES-GCM, key in the Android Keystore) and can be
    checked with *Test token*.
  - Import of `.gguf` files.
  - A memory-fit check before each load that asks before loading a model that is tight on, or
    over, the memory budget.
  - A Storage screen (Models → storage icon): each model's size on disk and when it was last
    used, free space, one-step clean-up of models not loaded in 30 days, leftover files from
    unfinished downloads or imports, and temporary files.
- Engine: llama.cpp b13071 through a small JNI layer.
  - Chat templates come from the GGUF via llama.cpp's own `common_chat`.
  - The KV cache is reused when the prompt starts the same as the last one.
  - Prompt cache: when you switch to another chat, the KV cache of the one you leave is saved
    to disk (`llama_state_seq_*`, in the app's cache directory). Coming back restores it
    instead of re-processing the history. Caches are tied to the model file, the chat template
    and the llama.cpp build. A cache over 512 MB isn't kept, the least recently used caches go
    above 1 GB in total, and deleted chats' caches are removed on start.
  - Long chats keep their newest turns to fit the context. From 60% full, a small meter in the
    top bar shows how full the context is. Tapping it (or More → Summarize & continue) asks
    the model to summarize the chat into a short note. The model then sees the note instead of
    the earlier messages, which stay visible.
  - Stop takes effect promptly, including during prompt processing, and keeps the part of the
    prompt that was already processed. Long prompts show a progress bar.
- Settings at three levels: global defaults, per model (name, system prompt, sampler, context
  size, threads, batch size, mmap, and a chat template override from the GGUF / a preset / custom
  Jinja with a live preview), and per chat (sampler overrides, system prompt). The most specific
  level that sets a value wins.
- Text files in chat: attach up to four text, Markdown, source-code or CSV files to a message with
  the system file picker (no storage permission). The model reads their contents before your text.
  Files share three quarters of the prompt's room in the context window, counted with the model's
  tokenizer; a longer file is shortened and says so. Binary files and encodings other than UTF-8 and
  UTF-16 (with a byte order mark) are refused. Contents are stored with the chat, are part of its
  JSON and Markdown exports, and are not sent off the device.
- Vision: models whose Hugging Face repo has an `mmproj` file get a "Vision" badge, and the
  projector downloads with the weights. In chat, attach up to four images with the system Photo
  Picker (no storage permission); llama.cpp's `libmtmd` encodes them. Images are kept in app
  storage, scaled to at most 1024 px. The memory-fit check counts the projector.
- GPU acceleration (experimental, off by default): llama.cpp's OpenCL backend for Snapdragon
  (Adreno) phones, offered only where the phone has an OpenCL driver. It falls back to the CPU
  when the GPU can't be used, and turns itself off after a crash during a GPU load. See
  [docs/GPU.md](docs/GPU.md); untested on real phones so far.
- A local benchmark (pp/tg tokens per second, and where the model runs).
- Local API server (off by default): an OpenAI-compatible endpoint for other apps, using the
  loaded model. See [Local API server](#local-api-server).
- English, Russian and Ukrainian, with proper plural forms and localized size units ("2,37 ГБ").
  On Android 13+ the language can be set for Lomio alone in system settings → Apps → Lomio.
- Large screens: on expanded windows (≥ 840dp wide and ≥ 480dp tall: tablets, unfolded
  foldables) the drawer stays open beside the chat; chat, settings and models keep a readable
  width on wide and landscape screens.

Not done yet: a vision projector for imported (local) models, importing split GGUF files. Screenshots of every screen are also posted by CI on each pull request.

## Moving models from PocketPal AI

Open **Models → Add model → From PocketPal AI**. Pick the original single-file GGUF from
shared storage to copy it into Lomio without another download. Android does not expose
[another app's private files](https://developer.android.com/about/versions/11/privacy/storage)
through the picker. Keep PocketPal installed until you have checked the model in Lomio.

If PocketPal downloaded the only copy, export a Pal configured with that model.
Use **Share → Lomio** with PocketPal’s original export filename to review the models
directly. For a renamed file, use **Choose Pal JSON** in the screen above.
You can also paste an HTTPS huggingface.co link on main or
`owner/repo/path/model.gguf`. Lomio reads the model references in
[the Pal export](https://github.com/a-ghorbani/pocketpal-ai/blob/main/src/utils/exportUtils.ts),
ignores local paths, prompts and credentials, and asks which repository to open.
Only a request to Hugging Face for the selected repository is needed. Check the highlighted
path, quantization, model license and size before tapping Download. File names can match
even after a revision changes. Chat exports do not contain model weights.

To save the original weights again, open **Models**, expand an installed model
and tap **Export GGUF**. Pick the destination with the Android file picker.
Use a local folder to avoid uploading the model to a cloud provider. For a split
model, save each shard under its original name in the same folder. A vision
projector is listed separately. Check the model license before redistributing
any files. Lomio copies the GGUF without converting it. Loading support in
another app depends on its engine version and available memory.

## Colors and appearance

Under **Settings → Appearance**, choose system, light or dark, then Lagoon, Iris,
Ember or Grove. Picking a palette overrides wallpaper colors. The black background
option applies only in dark mode.

<p align="center">
<img src="docs/screenshots/iris-black.png" width="207" alt="Iris with a black background after restarting Lomio">
<img src="docs/screenshots/grove-light.png" width="207" alt="Grove in light mode">
<img src="docs/screenshots/ember-dark.png" width="207" alt="Ember in dark mode">
</p>

## Coding with Ferride

Use a model already in the library or select **Models → For coding** for a
pinned Qwen2.5 Coder download. The three sizes are optional and leave the
first-run model choice unchanged. The small version is useful for trying
a short edit. Review generated code before using it.

Enable **Settings → Ferride** to let the editor list and load downloaded models
and generate replies through a bound Android service. Leave the HTTP API off if
you only need Ferride. The model stays in Lomio. The service checks Android's
sender UID, package and signing certificate on every request. Debug installations
must use the same debug key. The released apps recognize each other's production
certificates.

Only text you explicitly send from Ferride is used. Chats stay in the editor's
memory until you choose to link one. The last linked conversation can be resumed
from the editor. Ferride checks for new messages when you return to a linked
chat. If both apps edited it, save a separate copy to keep both versions.
Stopping further saves leaves the existing conversation in Lomio.
Linking a different conversation replaces that association and
keeps the old conversation in Lomio. Only complete text turns are shared. Images,
file attachments, reasoning and unrelated conversations are excluded. Switching off
access forgets the association. It never deletes your conversations.

## Local API server

Settings → **Local API server** turns on an OpenAI-compatible HTTP server so other apps can use
the model loaded in Lomio: Termux scripts, coding tools, chat front-ends, anything that lets you
set a base URL.

- **Off by default.** While it runs, a notification shows the address and has a Stop button. A
  foreground service (type `specialUse`) keeps the process and the model in memory.
- **127.0.0.1 only** unless you turn on *Allow devices on your Wi-Fi*. In that default mode any
  app on the phone can use the server without a key; turn on *Require the API key on this phone
  too* if you don't want that. Then it listens on all
  interfaces, and every request needs the API key shown in Settings
  (`Authorization: Bearer <key>`). In loopback mode, requests whose `Host` isn't
  `127.0.0.1`/`localhost` are refused (no DNS rebinding from web pages). JSON bodies must be
  sent as `application/json` (no cross-site form posts).
- **Endpoints:** `GET /v1/models` (the loaded model, named after its GGUF file) and
  `POST /v1/chat/completions`, with or without `"stream": true` (SSE, `data: [DONE]` at the
  end, `stream_options.include_usage` supported). Supported fields: `messages` (text content;
  `developer` counts as `system`), `temperature`, `top_p`, `top_k`, `min_p`, `max_tokens` /
  `max_completion_tokens`, `stop`, `seed`, `presence_penalty`, `frequency_penalty`,
  `repeat_penalty`, `chat_template_kwargs.enable_thinking`. Fields you leave out use Lomio's
  global and per-model settings. Reasoning models return their thoughts in
  `reasoning_content`, like llama.cpp's server. The `model` field is accepted but ignored: the
  server always answers with the loaded model.
- One reply at a time. Further requests wait their turn. While the app itself is writing a
  reply, requests get `503` with `Retry-After`. A client that disconnects stops its
  generation.

```sh
# From Termux on the phone (default port 8080):
curl http://127.0.0.1:8080/v1/models

curl http://127.0.0.1:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -d '{"messages":[{"role":"user","content":"Write a haiku about autumn"}]}'

# Streaming:
curl -N http://127.0.0.1:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -d '{"messages":[{"role":"user","content":"Count to five"}],"stream":true}'

# From a laptop on the same Wi-Fi (with Allow devices on your Wi-Fi turned on):
curl http://192.168.1.23:8080/v1/chat/completions \
  -H "Authorization: Bearer lomio-…" \
  -H "Content-Type: application/json" \
  -d '{"messages":[{"role":"user","content":"Hello"}]}'
```

With the OpenAI Python SDK: `OpenAI(base_url="http://127.0.0.1:8080/v1", api_key="unused")`
(use the real key in Wi-Fi mode).

## Architecture

The app is Kotlin and Jetpack Compose, with a thin C++ JNI layer over llama.cpp. There is no
Rust: see the decision update at the top of [docs/RESEARCH.md](docs/RESEARCH.md).

```
android/
├── llama/                 Android library: llama.cpp (git submodule, pinned to b13071)
│   ├── llama.cpp/         ← submodule
│   └── src/main/
│       ├── cpp/           CMakeLists.txt + lomio_jni.cpp (load, chat templates, streaming,
│       │                  cancel, KV-prefix reuse, images via libmtmd, GGUF reader, bench)
│       └── kotlin/        InferenceEngine (interface) + LlamaEngine (one native thread)
└── app/                   Compose UI and app logic (package dev.lomio)
    ├── data/              Room DB (models, chats, messages, FTS), DataStore settings,
    │                      Hugging Face client + resumable downloader (OkHttp, WorkManager)
    ├── domain/            pure logic: memory-fit estimate, settings resolution,
    │                      crash-loop guard, history grouping, chat state reducer
    ├── engine/            ModelManager (load/unload + guards), ChatService (runs turns)
    └── ui/                Chat, Models, Hugging Face search, Settings, Benchmark, About, drawer
```

How the parts work:

- **Native libraries.** On arm64, llama.cpp is built with `GGML_BACKEND_DL` and
  `GGML_CPU_ALL_VARIANTS` plus KleidiAI. Each ARM feature level gets its own CPU backend `.so`
  (armv8.0 up to armv9.2/SME), and the best one is loaded at runtime from
  `nativeLibraryDir`. x86_64 (emulator only) gets one SSE4.2 baseline module. arm64 also gets
  the OpenCL GPU backend as `liblomio-opencl.so`, loaded only when GPU acceleration is on
  ([docs/GPU.md](docs/GPU.md)). All native code is built as Release, with 16 KB page alignment.
- **Settings resolution.** For each setting, a value set on the chat wins, then the model's
  setting, then the global default.
- **Crash-loop guard.** The app writes a marker before each model load and clears it after the
  load's warm-up decode. If the process dies in between, the next launch does not auto-load that
  model and shows a banner instead. Auto-load only happens when the UI comes to the foreground,
  never when WorkManager starts the process. The model is unloaded after a configurable time in
  the background.
- **Why the last run ended.** On Android 11+ the first foreground after a kill reads the system's
  own exit history (`ApplicationExitInfo`) and shows one dismissible notice for a low-memory kill,
  a native crash or an ANR. A swipe-away, force stop or normal exit says nothing.
  Handled exits are remembered by identity (process, time and reason, never by comparing times), so
  a device clock set back can't hide a new one. The exit behind a notice counts as handled only once
  the notice has been drawn: a run that ends in onboarding shows it next time. Nothing leaves the
  device.
- **Untrusted input.** GGUF files (every part of a split model and the projector are opened and
  checked in Kotlin as one set before llama.cpp opens them: counts and lengths bounded by the
  file's size, the metadata llama.cpp would allocate bounded to 256 MiB at its peak, every tensor
  entirely inside the file by ggml's own type sizes; the files llama.cpp then loads must still be
  those very files, or the load is refused and released), Hugging Face replies (decoded one entry
  at a time; a listing over 2,000 GGUF files is refused, never cut), chat exports (every database
  row measured whole against the cursor window, id collisions; the same limits apply when writing
  one, so a backup Lomio writes is one it can restore), downloads (a size is required and
  never exceeded; the finished file must pass the GGUF check too) and local API requests (strict
  chunked framing) are parsed as hostile; a bad one is refused with a message. Lomio has no
  archive extraction.
- **Storage.** Models live in `noBackupFilesDir`. Backup and device-transfer rules exclude the
  models and the settings; the HF token is stored only as Keystore-encrypted ciphertext.

## Building

Prerequisites:

- JDK 17 or newer. CI uses Temurin 21; JDK 27 also works locally with the pinned Gradle 9.8.2.
- An Android SDK with platform 37, NDK `30.0.16248370` and CMake `3.31.6`. AGP installs the
  platform automatically once the licenses are accepted.
- Python 3: the OpenCL backend embeds its kernels at build time. `-Plomio.opencl=false` leaves
  the GPU backend out.

```sh
git clone --recurse-submodules https://github.com/FerraStack/lomio
cd lomio/android
echo "sdk.dir=$HOME/Android/Sdk" > local.properties   # if ANDROID_HOME isn't set
./gradlew testDebugUnitTest assembleDebug             # APK: app/build/outputs/apk/debug/
```

Faster local builds:

- `-Plomio.abis=arm64-v8a` builds llama.cpp for one ABI only.
- On a shared machine, add `--max-workers=4` and `CMAKE_BUILD_PARALLEL_LEVEL=4`.

The release APK never holds native libraries for another ABI than `arm64-v8a`, whatever
`-Plomio.abis` says; debug builds are not filtered, so emulators get `x86_64`.

The first build compiles llama.cpp: about 10–20 minutes per ABI on a laptop. CI caches it with
ccache.

## CI

[`.github/workflows/ci.yml`](.github/workflows/ci.yml) has five jobs. Two quick ones need no build:
**`llama-audit`** checks that the GGUF pre-validation still matches the pinned llama.cpp sources
([Updating llama.cpp](docs/RELEASING.md#updating-llamacpp)), and **`icon`** checks the launcher
icon files. The other three:

1. **`android`**:
   - checks out the repo with submodules and installs the NDK and CMake
   - runs `testDebugUnitTest`: JVM and Robolectric tests, plus Roborazzi screenshots
   - builds `assembleDebug`, checks the native libraries (no `libOpenCL.so`, 16 KB alignment)
     and uploads the APK and the screenshots as artifacts
2. **`emulator`** (pull requests and manual runs only), on an API 35 x86_64 emulator with the
   Pixel 7 profile:
   - captures the launch screen
   - runs `EndToEndChatTest` with llama2.c stories15M (21 MB, cached): import the GGUF, load
     it from the model sheet, send a message, wait for streamed tokens and the `tok/s` line,
     taking screenshots along the way
   - runs `KvCacheReuseTest` on the same model: stop during prompt processing, then check that
     the next identical prompt reuses the tokens decoded before the stop
   - runs `StorageEndToEndTest`: open Storage through the UI, check the model's size on disk,
     remove a leftover file and temporary files, delete the model and check its file is gone
   - runs `PromptCacheTtftTest` with the SmolVLM text model: leave a long chat, come back, and
     compare the time to first token with and without the saved cache (written to the job
     summary)
   - runs `GpuFallbackTest`: GPU acceleration on, where there is no GPU backend; the model
     must load on the CPU and show why, in the chat and on the Benchmark screen
   - runs `VisionChatTest` with SmolVLM-256M Q8_0 and its Q8_0 projector (279 MB, cached):
     attach an image through the attach button (the Photo Picker's intent is answered by
     espresso-intents), send a question and check for a non-empty answer
   - runs `ApiServerEndToEndTest`: switch the local API server on in Settings, then call
     `/v1/models` and `/v1/chat/completions` (streamed and plain) over HTTP against the real
     engine, and check the port closes when it's switched off
   - runs `ShortcutsEndToEndTest`: the latest-chat shortcut opens that chat, and the Quick
     Settings tile (added and clicked with `cmd statusbar`) opens a new chat with the message
     field focused
   - runs `ShareInEndToEndTest`: fires `am start -W -a android.intent.action.SEND` and
     `PROCESS_TEXT` (each start must exit 0 with "Status: ok", stderr included) and checks the
     text lands as an unsent draft with the chips; an oversized text is cut with a status line
     on the first screen; a shared image is attached, a fake one and an over-sized one are
     refused and leave no copy; intents sent straight at the activity with the wrong type, a
     `file://` or `http://` image, or wrongly typed extras change nothing (a valid share sent
     after them marks the end); the share survives first-run onboarding, a rotation and a
     recreation from saved state (from the chat and from the Models screen), and a fresh share
     afterwards still replaces it
   - runs `SplitModelTest`, over the network: downloads llama.cpp's own 3-part split test model
     (stories15M Q8_0, 26 MB, pinned commit) through the real download job, checks it's one
     model on Storage and in the list, loads it through the first part and gets a reply
   - fails on any crash of `dev.lomio` in logcat
3. **`screenshots-comment`** (pull requests): pushes the PNGs to the orphan `ci-screenshots`
   branch (only the latest run per PR is kept; a push that races another PR is rebased and
   retried) and creates or updates a single PR comment with a light/dark table.

[`screenshots-cleanup.yml`](.github/workflows/screenshots-cleanup.yml) deletes a PR's
screenshots when it closes and squashes the branch weekly. All actions are pinned to commit
SHAs (Dependabot proposes updates, and a monthly llama.cpp one); workflows default to
`contents: read`.

[`reproducible.yml`](.github/workflows/reproducible.yml) builds the unsigned arm64 release APK
twice, on two runners, in two checkout paths, without caches, compares the APKs entry by
entry, and checks that the only native libraries are `arm64-v8a` ones (on main, weekly, and on
PRs that touch the build or move a submodule).
[`release.yml`](.github/workflows/release.yml) builds, verifies, externally signs, and publishes
signed arm64 APKs with `SHA256SUMS` to GitHub Releases on `v*` tags. The store listing for F-Droid
lives in `fastlane/metadata/android/` (en-US, ru, uk). See [docs/RELEASING.md](docs/RELEASING.md).

## License

[Apache-2.0](LICENSE) for Lomio. [NOTICE](NOTICE) identifies the upstream projects.
The APK includes [license texts](android/app/src/main/assets/licenses) for the inference
engine, the PocketPal AI reference and other components. Model weights are separate downloads.
Check each model card for its terms before sharing or redistributing a model.

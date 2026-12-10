# Releasing Lomio

How a release is cut, signed, published on GitHub Releases, and built reproducibly for F-Droid.
The repository itself contains no signing keys or signing configuration in Gradle: release APKs
are built unsigned and signed externally with `apksigner`.

## Versioning

- `versionName` follows semver (`MAJOR.MINOR.PATCH`, e.g. `1.0.0`).
- `versionCode` goes up by 1 for every release that reaches users, including betas. F-Droid and
  Android refuse to install a lower `versionCode` over a higher one.
- Each `versionCode` gets a changelog in every store language, at
  `fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt`. Keep it short: F-Droid
  shows it as plain text, and Play limits it to 500 characters.

## Store listing (fastlane)

F-Droid and other stores read `fastlane/metadata/android/`:

```
fastlane/metadata/android/
├── en-US/  title.txt, short_description.txt (≤ 80 chars), full_description.txt (basic HTML),
│           changelogs/<versionCode>.txt, images/icon.png (512×512), images/phoneScreenshots/1.png…
├── ru/     the same in Russian
└── uk/     the same in Ukrainian
```

Locales without their own icon or screenshots fall back to `en-US`. The launcher icon's
VectorDrawables and foreground PNG are rebuilt from `branding/icon/` via `branding/icon/tools/build.sh`.
`en-US/images/icon.png` is a copy of `branding/icon/icon-512.png`, which `build.sh` does not
write; copy it over after replacing the artwork (see
[branding/icon/README.md](../branding/icon/README.md#store-listing)).

**Screenshots** come from the Roborazzi set CI renders on every PR (`ScreenshotTest`, fake
data, Pixel 7 size). To refresh them:

1. Take the PNGs from the latest main or PR run. They're on the `ci-screenshots` branch, or in
   the `screenshots` artifact.
2. Copy them, renamed in display order, into `images/phoneScreenshots/`.
3. Use the `ru_*` and `uk_*` captures for the localized folders.

Keep the set small (6–8). Light theme reads best in store galleries.

## Cutting a release

1. Update `versionCode`, `versionName` (in `android/app/build.gradle.kts`) and the three
   changelogs. Merge to `main`.
2. Check that **CI** and **Reproducible build** are green on that commit (see below).
3. Tag `main` and push the tag:

   ```sh
   git tag -s v1.0.0 -m "Lomio 1.0.0"
   git push origin v1.0.0
   ```

4. [`.github/workflows/release.yml`](../.github/workflows/release.yml) runs automatically on any
   pushed `v*` tag (and can also be triggered manually via `workflow_dispatch`):
   - **`version`**: checks that the tag `vX.Y.Z` matches `versionName` in
     `android/app/build.gradle.kts` and that the tagged commit is an ancestor of `origin/main`.
   - **`build`**: builds the unsigned arm64 release APK
     (`-Plomio.abis=arm64-v8a assembleRelease --no-configuration-cache`), verifies that the only
     native libraries are `arm64-v8a` ones, that the engine is there and `libOpenCL.so` is not
     (`scripts/ci/check-release-libs.sh`) and that the APK is 16 KB aligned
     (`zipalign -c -P 16 -v 4`),
     signs it externally with `apksigner` into `dist/lomio-<version>-arm64-v8a.apk`, verifies the
     signature with `apksigner verify --verbose`, writes `SHA256SUMS`, uploads both `dist/` and
     the R8 `mapping.txt` as workflow artifacts, and removes the temporary keystore file in
     `if: always()`.
   - **`publish`**: downloads `dist/`, checks `sha256sum --check SHA256SUMS`, and publishes the
     GitHub Release (`lomio-<version>-arm64-v8a.apk` and `SHA256SUMS`, marked as prerelease if
     the tag contains `-`).

The release body opens with a **Which file do I download?** block (the APK for phones, what the
other file is, and how to update), followed by GitHub's generated notes. The block lives in the
publish job of `release.yml`; change it there when the published files change, and keep it at the
top when you edit a release body by hand.

## Debug builds

The debug build is a separate app: applicationId `dev.lomio.debug`, version suffix `-debug`,
launcher label "Lomio (debug)". It installs beside a release install and cannot take its place or
block its next update; CI checks the uploaded APK's applicationId. The instrumentation package is
`dev.lomio.debug.test`. Static launcher shortcuts name their package literally, so
`android/app/src/debug/res/xml/shortcuts.xml` is the debug copy of the main file.

## Minified smoke build

The `smoke` build type starts from the release block (R8 and resource shrinking, the same rules),
so it exercises what ships. It has applicationId suffix `.smoke`, version suffix `-smoke`, launcher
label "Lomio (smoke)", and the throwaway debug signing config. Its ABI filter is `x86_64` only, so it
is built with `-Plomio.abis=x86_64`; the release and debug APKs keep their own filters. The
`minified-smoke` job in `ci.yml` checks the APK's identity and minified configuration before install,
then drives the UI on the hosted emulator with a tiny GGUF. It is never published.

## Signing

`android/app/build.gradle.kts` intentionally has no `signingConfigs` block so release builds come
out unsigned and reproducible for F-Droid.

For GitHub Releases, `.github/workflows/release.yml` signs the unsigned APK externally with
`apksigner` using four repository secrets:

- `ANDROID_KEYSTORE_BASE64` — base64-encoded release keystore
- `ANDROID_STORE_PASSWORD` — keystore password
- `ANDROID_KEY_ALIAS` — key alias inside the keystore
- `ANDROID_KEY_PASSWORD` — key password

To build and sign locally by hand:

```sh
git clone --recurse-submodules --branch v1.0.0 https://github.com/FerraStack/lomio
cd lomio/android
./gradlew -Plomio.abis=arm64-v8a assembleRelease --no-configuration-cache
# -> app/build/outputs/apk/release/app-release-unsigned.apk
apksigner sign --ks <keystore> --ks-key-alias <alias> \
  --out lomio-1.0.0-arm64-v8a.apk app/build/outputs/apk/release/app-release-unsigned.apk
apksigner verify --verbose --print-certs lomio-1.0.0-arm64-v8a.apk
```

## F-Droid

F-Droid builds the app from source on its own servers. Inclusion means a merge request to
[fdroiddata](https://gitlab.com/fdroid/fdroiddata) with `metadata/dev.lomio.yml`.

A starting point for the build recipe (the fdroiddata reviewers will adjust it):

```yaml
Categories:
  - Science & Education
  - Writing
License: Apache-2.0
SourceCode: https://github.com/FerraStack/lomio
IssueTracker: https://github.com/FerraStack/lomio/issues

RepoType: git
Repo: https://github.com/FerraStack/lomio

Builds:
  - versionName: 1.0.0
    versionCode: 1
    commit: v1.0.0
    subdir: android/app
    submodules: true
    sudo:
      - apt-get update
      - apt-get install -y python3
    gradle:
      - yes
    gradleprops:
      - lomio.abis=arm64-v8a
    ndk: 30.0.16248370

AutoUpdateMode: Version
UpdateCheckMode: Tags
```

Things F-Droid checks, and where we stand:

- **No proprietary dependencies.** The app uses AndroidX, Compose, Room, WorkManager, OkHttp,
  kotlinx and llama.cpp; no Google Play Services, Firebase or analytics. The Photo Picker is
  started through an intent, not a library.
- **Native code built from source, no downloads during the build.** llama.cpp (MIT), Arm's
  KleidiAI (Apache-2.0) and the Khronos OpenCL headers (Apache-2.0) are git submodules. ggml
  would otherwise download a KleidiAI release archive at configure time; the build points it at
  the submodule instead, and fails with a clear message if a llama.cpp update wants another
  KleidiAI version. Nothing prebuilt is shipped. The OpenCL `libOpenCL.so` used for linking
  is a stub generated during the build and is never packaged; at runtime the phone's own driver
  is used. The OpenCL kernels are compiled at build time with Python 3.
- **Network.** Downloads come only from huggingface.co, when the user asks. The optional local
  API server is off by default. F-Droid may still flag the app with `NonFreeNet` for the
  Hugging Face download feature; that is a reviewer's call.
- **Reproducible builds.** These let F-Droid ship the developer-signed APK instead of signing
  its own. See the next section.

## Updating llama.cpp

llama.cpp is a submodule pinned to an upstream commit (`android/llama/llama.cpp`). Dependabot
proposes an update once a month (`.github/dependabot.yml`): the newest `vX.Y.Z` release tag above
the pin, or the tip of upstream's default branch if there is none. It only opens a pull request;
a person reviews and merges it. To update by hand, for example to a `bNNNN` build tag:

```sh
cd android/llama/llama.cpp
git fetch --depth 1 origin refs/tags/bNNNN:refs/tags/bNNNN
git checkout bNNNN
cd .. && git add llama.cpp
```

What to do on the pull request, whoever opened it:

1. **Read the upstream changes** that reach the app: `include/llama.h`, `common/chat.h`,
   `common/common.h`, `common/sampling.h`, `tools/mtmd/mtmd*.h`, and the `CMakeLists.txt` files of
   the root, `ggml`, `ggml/src`, `ggml/src/ggml-opencl` and `tools/mtmd`. Look for **new options
   that default to ON**: they change the shipped libraries without a compile error. A shallow
   submodule holds no history, so fetch both revisions before `git diff`.
2. **Fix the JNI layer and CMake** (`android/llama/src/main/cpp`). If ggml asks for another
   KleidiAI, the arm64 configure step fails and names the submodule to move. Move the OpenCL
   headers only if the backend no longer compiles against them.
3. **Re-audit the GGUF pre-validation** (`android/llama/src/main/kotlin/dev/lomio/llama/GgufHeader.kt`).
   The native loader reads some metadata with typed accessors that abort the process on a file
   storing another type, so the Kotlin check refuses such files first. Run
   `python3 -I scripts/ci/audit-llama-gguf.py`, then:
   - *projector key* messages: change `PROJECTOR_KEY_TYPES` to match
     `tools/mtmd/mtmd-model.cpp`, and the cases in `GgufHeaderTest`;
   - *`prefix`* messages: the reader builds `clip.<modality>.*` keys from other names, or in another
     way. Read how, then update `MODALITIES` in the script (or how it reads the assignment) and the
     `modality` list in `PROJECTOR_KEY_TYPES`;
   - *tensor types*: extend `BLOCK_SIZES` / `TYPE_SIZES` from `ggml/src/ggml.c`;
   - *raw accessor uses changed*: read the added or removed `gguf_get_val_*` / `gguf_get_arr_*`
     calls. A new one reachable from loading a model or projector must check the stored type
     itself, or get a check in `GgufHeader`. Then update `RAW_ACCESSORS` in the script.

   The script counts; it can't judge a changed condition around an existing call. So also read the
   upstream diff of `ggml/src/gguf.cpp` (`general.alignment` among others) and of
   `src/llama-model-loader.cpp` (`split.no`), and check that the strings the JNI layer copies out
   (`nativeReadGguf` and `nativeModelInfo` in `lomio_jni.cpp`) still have their length limits.
4. **Update the written pin**: the JNI header comment, `README.md`, and
   `docs/recommended-models.md`.

What CI proves on such a pull request:

| Check | Proves | Does not prove |
|---|---|---|
| llama.cpp pin audit | the projector key table, tensor type count and raw accessor counts match the pinned source | that an existing call's own check is still right |
| Unit tests, screenshots, debug APK | both ABIs compile and link, the Kotlin GGUF checks hold, no `libOpenCL.so` is packaged, every `.so` is 16 KB aligned | anything at run time |
| Emulator end-to-end | the real engine loads a tiny text model and a tiny vision model, chats, reuses its cache; the native reader survives wrong-typed metadata (x86_64, CPU) | arm64 CPU kernels, KleidiAI, the OpenCL GPU backend, other model families, speed |
| Reproducible build | two arm64 release builds are identical and hold `arm64-v8a` libraries only, with the engine | that F-Droid's environment builds the same bytes |

Before a release that carries a new llama.cpp, run one chat on a real arm64 phone, and one with
GPU acceleration on a Snapdragon phone if there is one: CI can't.

## Reproducible builds

`.github/workflows/reproducible.yml` builds the unsigned arm64 release APK twice:

- on two separate runners
- in two different checkout paths
- with no ccache and no Gradle build cache

It then compares the two APKs entry by entry with `scripts/ci/repro-compare.sh`. Signature
files are excluded. The result, and any differing entries, appear in the job summary. If native
libraries differ, the summary also shows the first differing strings, which usually point
straight at the cause (a path or a date). Last, `scripts/ci/check-release-libs.sh` checks the
APK's `lib/` folder: `arm64-v8a` only (the release build type's `abiFilters` in
`android/app/build.gradle.kts`; debug builds are not filtered), the engine present and no
`libOpenCL.so`.

The workflow runs on pushes to main, weekly, by hand, and on PRs that touch the build or move a submodule.

What keeps the build reproducible:

- **No absolute paths in native code.** `-ffile-prefix-map` maps the checkout and the NDK to
  fixed prefixes (`android/llama/src/main/cpp/CMakeLists.txt`). Without it, `__FILE__` in
  ggml's asserts embeds the build machine's paths.
- **Pinned tools.** The NDK (`30.0.16248370`), CMake (`3.31.6`), the Gradle wrapper and the
  AGP version are all pinned. F-Droid must use the same NDK.
- **No timestamps or build machine data** in `BuildConfig` or resources.
- **One R8 keep rule** (`android/app/proguard-rules.pro`). The R8 that AGP 9.5 bundles sometimes
  narrowed one parameter of kotlinx.coroutines' `emitAbort`, so two builds of one commit differed
  in `classes.dex` and `assets/dexopt/baseline.prof`. The rule keeps that signature as declared.
  Remove it once AGP bundles R8 9.6 or newer. If those two entries differ again, compare the two
  dex files with `dexdump -d` to find the method that changed.

To check two builds by hand:

```sh
bash scripts/ci/repro-compare.sh a/app-release-unsigned.apk b/app-release-unsigned.apk
```

To compare an F-Droid build with a signed release, strip the signature first, or use
[`apksigcopier`](https://github.com/obfusk/apksigcopier), F-Droid's own tool for this.

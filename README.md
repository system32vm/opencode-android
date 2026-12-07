# OpenCode Local

My personal fork of the OpenCode Android app, modified so the OpenCode
engine runs on the phone instead of on a computer. On first launch,
*Run on This Phone* downloads the engine (checksum-verified), starts it
locally, and the app connects to `127.0.0.1:4096` with no pairing. Pairing
with a computer server still works as upstream.

Fork-specific work lives on the [`engine`](https://github.com/system32vm/opencode-android/tree/engine)
branch; the default branch here stays `dev`. Engine bundles are assembled
weekly in [system32vm/opencode-engine](https://github.com/system32vm/opencode-engine)
from the official binary, with `nemoobc/opencode-termux` as fallback.
Updates are announced in Settings → Local engine and install only on tap.
Releases are sideload APKs, currently debug-signed (uninstall before updating).

Built on [anomalyco/opencode-android](https://github.com/anomalyco/opencode-android)
(MIT) with the official [anomalyco/opencode](https://github.com/anomalyco/opencode)
engine; bundles contain Alpine musl loader/libraries under their own licenses.

- [anomalyco/opencode-android](https://github.com/anomalyco/opencode-android)
- [anomalyco/opencode](https://github.com/anomalyco/opencode)
- [nemoobc/opencode-termux](https://github.com/nemoobc/opencode-termux)
- [Alpine Linux](https://www.alpinelinux.org)
- [musl](https://musl.libc.org)

---

# OpenCode for Android (upstream README)

The OpenCode app for Android, in Kotlin with Jetpack Compose and Material 3
Expressive. The iOS app is the spec: same features, flows, copy and server contract, with
Android-native visuals. Contributor and agent rules are in [AGENTS.md](AGENTS.md); parity with
iOS is tracked file by file in [docs/parity](docs/parity/README.md).

## Contributing

We don't accept pull requests from outside contributors. Open an
[issue](https://github.com/anomalyco/opencode-android/issues) instead: our agent triages every
issue automatically and the team picks up the work.

## Try it on Android

**From Google Play (Anomaly team):** open
https://play.google.com/apps/internaltest/4698009188042349382 with your @anoma.ly Google
account, tap **Become a tester**, then install OpenCode from Play. Every release (a `v*` GitHub
Release) arrives as a Play update. Details in [docs/releasing.md](docs/releasing.md).

**Sideload instead:** every release has an APK on its
[GitHub release](https://github.com/anomalyco/opencode-android/releases/latest). It runs on
Android 13 or newer.

1. On your phone, open
   [opencode-android.apk](https://github.com/anomalyco/opencode-android/releases/latest/download/opencode-android.apk).
2. Open the downloaded file. Android asks to allow installing apps from your browser: tap
   **Settings**, turn on **Allow from this source**, then go back and tap **Install**.
3. Open **OpenCode** and pair with your computer: run `opencode pair --remote` there (works from
   any network) or type `/pair` in OpenCode, then scan the code. **Enter a Server Manually**
   works too.

To update, install a newer release's APK over it. The APK and the Google Play build are signed
with different keys, so to switch from one to the other, uninstall first.

To install from a computer instead: `adb install -r opencode-android.apk`.

Every push to `dev` also publishes a debug build as the rolling
[`dev-latest` pre-release](https://github.com/anomalyco/opencode-android/releases/tag/dev-latest).
It installs beside the release app, and its version (Settings, at the bottom) ends with the
commit it was built from (for example `0.1.0-6be3053`). Each one is signed with a new debug key,
so uninstall the previous debug build before installing the next.

## Build

```sh
scripts/check.sh                 # assemble, lint and unit tests for every module (what CI runs)
./gradlew :app:assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
```

Needs JDK 17 and the Android SDK with platform 37.

## License

OpenCode Android is licensed under the [MIT License](LICENSE).

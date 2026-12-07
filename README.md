# OpenCode Local — this fork

An autonomous fork of the OpenCode Android app: it does not need a computer.
On first launch you can run the OpenCode engine **on the phone itself**
(first-run screen → *Run on This Phone*), and the app connects to the local
server on `127.0.0.1:4096` with no pairing. Pairing with a computer's
OpenCode server still works exactly as upstream.

- Everything fork-specific lives on the **`engine`** branch
  (embedded engine in `:server`, first-run install, Settings → Local engine);
  the default branch stays the usual `dev`.
- The engine bundle is downloaded on first run and checksum-verified;
  updates are announced, never installed without a tap in Settings.
- Releases on the right are this fork's APKs (signed with a throwaway debug
  key for now; uninstall the previous build before installing a new one).

## Credits

- **anomalyco/opencode-android** — the original app this fork is built on.
  Thank you: most of this codebase is theirs.
- **anomalyco/opencode** — the OpenCode engine binary itself.
- **nemoobc/opencode-termux** — the Android/Termux packaging recipe
  (musl loader, interp patching, DNS repointing) that made the engine run
  on a phone, and the fallback bundle source.
- **Alpine Linux** — musl loader and libraries used in our own bundles
  (see the `system32vm/opencode-engine` repo, which assembles them weekly).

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

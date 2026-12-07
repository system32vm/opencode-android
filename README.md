# OpenCode Local

The OpenCode Android app, forked to run **on the phone itself** — no computer needed.

On first launch, *Run on This Phone* downloads the OpenCode engine into the
app (checksum-verified), starts it locally, and the app connects to it on
`127.0.0.1:4096` — no pairing. Pairing with a computer's OpenCode server
works exactly as upstream, too.

## Install

Download the APK from this repo's Releases and sideload it (Android 13+).
Each new build has a different throwaway signing key for now, so uninstall
the previous build first. The engine itself is downloaded by the app on
first run; engine updates are announced in Settings → Local engine and only
install when you tap **Update**.

## About this fork

Everything fork-specific lives on the **`engine`** branch (embedded engine,
first-run install, Settings → Local engine). This `dev` branch keeps the
upstream layout; its README is this one so the landing page says what the
fork is.

## Credits

- **anomalyco/opencode-android** — the original app this fork is built on.
  Most of this codebase is theirs. Thank you.
- **anomalyco/opencode** — the OpenCode engine binary itself.
- **nemoobc/opencode-termux** — the Android packaging recipe (musl loader,
  interp patching, DNS repointing) that made the engine run on a phone,
  and the fallback bundle source.
- **Alpine Linux** — musl loader and libraries in our own bundles
  (see the `system32vm/opencode-engine` repo).

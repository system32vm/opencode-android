# OpenCode Local

My personal fork of the OpenCode Android app, modified so the OpenCode
engine runs on the phone instead of on a computer. On first launch,
*Run on This Phone* downloads the engine (checksum-verified), starts it
locally, and the app connects to `127.0.0.1:4096` with no pairing. Pairing
with a computer server still works as upstream.

Fork-specific work lives on the
[`engine`](https://github.com/system32vm/opencode-android/tree/engine)
branch; this branch keeps the upstream layout. Engine bundles are
assembled weekly in [system32vm/opencode-engine](https://github.com/system32vm/opencode-engine)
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

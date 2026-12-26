# kiteffmpeg-web

The web codec modules of [KiteFFmpeg](https://github.com/yuroyami/KiteFFmpeg), a Kotlin Multiplatform
binding to FFmpeg. A Kotlin/Wasm or Kotlin/JS app needs them, because a browser cannot link FFmpeg into
the Kotlin binary. The package has no JavaScript API of its own.

| Files | Use |
|---|---|
| `kite.mjs`, `kite.wasm` | `KiteFFmpegWeb.attach`, for most pages |
| `kite-jspi.mjs`, `kite-jspi.wasm` | `KiteFFmpegWeb.attachAsyncRuntime`, in an engine with JavaScript Promise Integration |
| `kite-asyncify.mjs`, `kite-asyncify.wasm` | `KiteFFmpegWeb.attachAsyncRuntime`, in every engine |

Install the version of the KiteFFmpeg library that your app depends on:

```
npm install --save-exact kiteffmpeg-web@<version>
```

[Getting started](https://yuroyami.github.io/KiteFFmpeg/getting-started/#set-up-the-web) shows the few
lines of Kotlin that hand a module to the library.

## Licences

The `.wasm` files contain FFmpeg (LGPL-2.1-or-later) and dav1d (BSD-2-Clause).
`licenses/THIRD-PARTY.txt` lists everything in them and says where the source is. An app that ships
these files has to ship the texts in `licenses/` too. KiteFFmpeg itself is under the Apache License 2.0.

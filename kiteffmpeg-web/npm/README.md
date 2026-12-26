# kiteffmpeg-web

The web codec modules of [KiteFFmpeg](https://github.com/yuroyami/KiteFFmpeg), a Kotlin Multiplatform
binding to FFmpeg. A Kotlin/Wasm or Kotlin/JS app needs them, because a browser cannot link FFmpeg into
the Kotlin binary. The package has no JavaScript API of its own.

| Files | Use |
|---|---|
| `kite.mjs`, `kite.wasm` | `KiteFFmpegWeb.attach`, for most pages |
| `kite-full.mjs`, `kite-full.wasm` | the same, for a page that also plays DTS, Windows Media and Flash files |
| `kite-jspi.mjs`, `kite-jspi.wasm` | `KiteFFmpegWeb.attachAsyncRuntime`, in an engine with JavaScript Promise Integration |
| `kite-asyncify.mjs`, `kite-asyncify.wasm` | `KiteFFmpegWeb.attachAsyncRuntime`, in every engine |

Install the version of the KiteFFmpeg library that your app depends on:

```
npm install --save-exact kiteffmpeg-web@<version>
```

Name the default export of `kite.mjs` in your Kotlin code, and give the module that it makes to the library:

```kotlin
@JsModule("kiteffmpeg-web/kite.mjs")
private external fun codecModule(): Promise<JsAny>

suspend fun loadCodec() = KiteFFmpegWeb.attach(codecModule().await())
```

webpack and Vite 8 find `kite.wasm` through `kite.mjs`. The development server of Vite 6 and 7 needs
`optimizeDeps: { exclude: ['kiteffmpeg-web'] }` in its configuration. Give the files to `attach()` and not their address to `load()`, because
a bundler renames both. webpack 5.114.0 to 5.114.4 break `kite.mjs` in a production build, so use 5.113.0, or set
`optimization.minimizeOptions.javascript` to `{ compress: { passes: 2, inline: false } }`.

## Licences

The `.wasm` files contain FFmpeg (LGPL-2.1-or-later) and dav1d (BSD-2-Clause).
`licenses/THIRD-PARTY.txt` lists everything in them and says where the source is. An app that ships
these files has to ship the texts in `licenses/` too. KiteFFmpeg itself is under the Apache License 2.0.

# Module kiteffmpeg

A coroutine-first Kotlin Multiplatform API over FFmpeg's libav* libraries.

`MediaSource` to demux and decode, `FilterGraph` for any FFmpeg filter chain,
`MediaSink` to encode and mux, and `Transcoder`/`Remuxer` for the whole pipeline
in one call. Kotlin/Native calls FFmpeg through cinterop, and the JVM and Android call it through a
JNI library over the same C helpers. The Android AAR carries `libkitecodec_jni.so` for
`arm64-v8a`, `armeabi-v7a` and `x86_64` at `minSdk` 26. The JVM gets the library for macOS
arm64, macOS x64, Linux x64, Linux arm64 and Windows x64 from one jar per platform, and on any other platform the first call throws
`UnsatisfiedLinkError`. `wasmJs` and `js` read and decode through a generated binding, once their
WebAssembly module is loaded. There is no `ffmpeg` process. The FFmpeg binaries are inside the
published artifacts, so an app installs nothing.

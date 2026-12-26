package io.github.yuroyami.kiteffmpeg

import ffmpeg.ffkmp_fmt_alloc_output_files
import ffmpeg.ffkmp_fmt_alloc_output_io
import ffmpeg.kc_file_sink
import ffmpeg.kc_fmt_ctx
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value

/** One [ByteSinkBridge] behind the C output bridge's opaque. The muxer disposes [ref] once it freed the output. */
internal class ByteSinkState(val bridge: ByteSinkBridge) {
    val scratch = ByteArray(64 * 1024)
    val ref: StableRef<ByteSinkState> = StableRef.create(this)
}

/* The C-callable trampolines. Non-capturing by staticCFunction's rule: all state arrives through
 * the opaque StableRef. write returns 0 or KC_IO_ERR (-2), seek the new position or KC_IO_ERR.
 * Exceptions must NEVER unwind into C. */
@OptIn(ExperimentalForeignApi::class)
private val byteSinkWrite = staticCFunction { opaque: COpaquePointer?, buf: CPointer<UByteVar>?, len: Int ->
    val state = opaque!!.asStableRef<ByteSinkState>().get()
    state.bridge.guard(refused = -2) {
        val src = buf!!
        var done = 0
        while (done < len) {
            val piece = minOf(len - done, state.scratch.size)
            // One C copy, for the same reason as the byte source's.
            copyFrom((src + done)!!, state.scratch, piece)
            state.bridge.sink.write(state.scratch, 0, piece)
            done += piece
        }
        0
    }
}

@OptIn(ExperimentalForeignApi::class)
private val byteSinkSeek = staticCFunction { opaque: COpaquePointer?, offset: Long, _: Int ->
    val bridge = opaque!!.asStableRef<ByteSinkState>().get().bridge
    bridge.guard(refused = -2L) {
        bridge.sink.seek(offset)
        offset
    }
}

/** An output context over [state], or FFmpeg's refusal as an exception. */
@OptIn(ExperimentalForeignApi::class)
internal fun allocOutputIo(state: ByteSinkState, format: String): CPointer<kc_fmt_ctx> = memScoped {
    val slot = allocPointerTo<kc_fmt_ctx>()
    val rc = ffkmp_fmt_alloc_output_io(
        slot.ptr, format.forCArgument(), state.ref.asCPointer(), byteSinkWrite, if (state.bridge.seekable) byteSinkSeek else null,
    )
    if (rc < 0) throw FFmpegException(avError(rc))
    slot.value ?: throw FFmpegException(FFmpegError.Internal("the output open returned no context"))
}

/* The files of a stream, contract as kc_file_sink in kitecodec_helpers.h: open answers 0 with the
 * file's StableRef, close takes that ref back exactly once, and a failure is KC_IO_ERR (-2). */
@OptIn(ExperimentalForeignApi::class)
private val fileOpen = staticCFunction { opaque: COpaquePointer?, name: CPointer<ByteVar>?, file: CPointer<COpaquePointerVar>? ->
    val made = opaque!!.asStableRef<FileSinkBridge>().get().create(name!!.toKString())
    if (made == null) {
        -2
    } else {
        file!!.pointed.value = ByteSinkState(made).ref.asCPointer()
        0
    }
}

@OptIn(ExperimentalForeignApi::class)
private val fileClose = staticCFunction { opaque: COpaquePointer?, file: COpaquePointer?, whole: Int ->
    val state = file!!.asStableRef<ByteSinkState>().get()
    state.ref.dispose()
    if (opaque!!.asStableRef<FileSinkBridge>().get().end(state.bridge, whole != 0)) 0 else -2
}

@OptIn(ExperimentalForeignApi::class)
private val fileDelete = staticCFunction { opaque: COpaquePointer?, name: CPointer<ByteVar>? ->
    if (opaque!!.asStableRef<FileSinkBridge>().get().delete(name!!.toKString())) 0 else -2
}

/** An output context whose muxer opens many files, at [path] or in [files], or FFmpeg's refusal as an exception. */
@OptIn(ExperimentalForeignApi::class)
internal fun allocOutputFiles(path: String, format: String, files: StableRef<FileSinkBridge>?): CPointer<kc_fmt_ctx> = memScoped {
    val slot = allocPointerTo<kc_fmt_ctx>()
    val sink = files?.let { state ->
        alloc<kc_file_sink>().apply {
            opaque = state.asCPointer()
            open_fn = fileOpen
            write_fn = byteSinkWrite
            close_fn = fileClose
            delete_fn = fileDelete
        }.ptr
    }
    val rc = ffkmp_fmt_alloc_output_files(slot.ptr, format.forCArgument(), path.forCArgument(), sink)
    if (rc < 0) throw FFmpegException(avError(rc))
    slot.value ?: throw FFmpegException(FFmpegError.Internal("the output open returned no context"))
}

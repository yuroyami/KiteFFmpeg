package io.github.yuroyami.kiteffmpeg

/**
 * Opens the other addresses that media read through a [MediaByteSource] refers to.
 *
 * An HLS playlist names more bytes than its own: its variant playlists, its segments and its
 * encryption keys. FFmpeg asks for each of them by address, and [open] answers with the bytes at
 * that address. Pass an opener to the byte-source [MediaSource.open] together with the playlist's
 * `url`, so that the relative addresses in the playlist resolve against it.
 *
 * - An address arrives absolute, for example `https://cdn.example/live/seg-12.ts`.
 * - An AES-128 segment arrives as the address of its encrypted bytes. The key arrives through
 *   this opener too, and KiteFFmpeg decrypts the segment itself.
 * - A live playlist asks for its own address again each time it reloads.
 * - A `data:` address never arrives. FFmpeg reads the bytes inside it itself, through its `data`
 *   protocol, which every build carries, the web codec module's included.
 * - A byte source that came through a redirect says where it came from in
 *   [MediaByteSource.location], and the addresses inside it resolve against that.
 * - A byte source it returns is never asked for [MediaByteSource.takeTags], because FFmpeg reads
 *   no tags from one.
 *
 * The addresses come from the media, and the media is untrusted input. FFmpeg does not check the
 * scheme of an address when a source has an opener, so the opener decides which addresses open.
 * Open only the schemes and hosts you expect, and return null for every other address.
 *
 * FFmpeg picks the reader by the bytes, so a source can also turn out to be an `ffconcat` script or an
 * SDP text. FFmpeg does not ask the opener for an address of those two. It refuses the address, unless
 * the option `protocol_whitelist` names its protocol, and then opens it with its own client.
 *
 * Threading and blocking follow [MediaByteSource]. Calls arrive on the thread that drives the
 * demuxer, one at a time, and [open] may block, for example on a network request. A null or an
 * exception fails that one address. FFmpeg's HLS demuxer then logs the failure and moves to the
 * next segment, and a failure during the open fails the open.
 *
 * Lifetime. The [MediaSource] owns every byte source that [open] returns. FFmpeg closes each one
 * when it has read what it needs, and the rest close with the MediaSource.
 *
 * On the web, callbacks are synchronous. In a Worker or Node, [open], [MediaByteSource.read] and
 * [MediaByteSource.seek] may perform synchronous I/O. Each child is read on demand with bounded
 * scratch storage, without a whole-resource size cap, and remains owned until FFmpeg closes it or
 * the parent closes. Known and unknown lengths, forward-only sources and changing [MediaByteSource.size]
 * follow the same contract as the other backends. No callback may return a promise or suspend.
 *
 * On a browser page, callbacks must answer from bytes already available. Each child is still
 * staged whole into the codec module's memory, up to 512 MiB, and closed straight away. A finite
 * source of unknown length is staged to EOF within that bound. Use a Worker for streaming or
 * synchronous range requests. The backend does not perform HTTP requests or choose their policy.
 */
public fun interface MediaByteOpener {

    /** The bytes at [url], or null to refuse the address. */
    public fun open(url: String): MediaByteSource?

    /**
     * The bytes at [url] for a read of one byte range, or null to refuse the address (#282).
     *
     * KiteFFmpeg calls this method for an HLS segment or initialization section that has a byte
     * range (`EXT-X-BYTERANGE`, or `BYTERANGE` in `EXT-X-MAP`), and [open] with the address alone
     * for every other address. The range starts at [offset] and holds [length] bytes, or runs to
     * the end of the file when [length] is null.
     *
     * The range is information for the opener and changes nothing else. The returned source still
     * reads the whole file and stands at byte 0. Right after the open, KiteFFmpeg moves it to
     * [offset], by a seek when it is seekable and by reading past the bytes before it when it is
     * not. Then KiteFFmpeg reads [length] bytes at most, or to the end when [length] is null.
     *
     * So an opener that ignores the range behaves as before. An opener that starts its first
     * request at [offset], or that waits for the first seek before it requests anything, saves
     * the request from byte 0.
     *
     * The default calls [open] with [url].
     */
    public fun open(url: String, offset: Long, length: Long?): MediaByteSource? = open(url)

    /**
     * Makes an [open] that waits return soon, because nobody needs its answer any more (#381):
     * [MediaSource.cancelRead], [MediaSource.interrupt] or an [OpenInterrupt] ended the read, the
     * seek or the open of the media that asked for the address.
     *
     * It is called only while an [open] runs, on the thread that asked for the stop, so it must be
     * safe to call from another thread than the one inside [open]. It must not wait, and a second
     * call must change nothing. The [open] it cuts may throw or return null. When it still returns a
     * source, KiteFFmpeg closes that source and reads nothing from it. An address that FFmpeg asks
     * for after a later seek is a new [open], and it is to be answered as usual.
     *
     * The default does nothing, and the [open] in flight then ends when it has its answer. On the web
     * it is never called, because nothing else runs there while an [open] runs.
     */
    public fun cancelOpen() {}
}

/**
 * The error for a nested opener when the linked FFmpeg lacks KiteFFmpeg's trust_io_open patch.
 * Without the patch, FFmpeg's HLS demuxer refuses every https address before the opener sees it.
 */
internal fun nestedOpenerNeedsPatchedFFmpeg(): FFmpegException = FFmpegException(
    FFmpegError.Unsupported(
        FFmpegError.AVERROR_PATCHWELCOME,
        "the linked FFmpeg lacks KiteFFmpeg's trust_io_open patch, so a nested opener cannot serve " +
            "HLS. Build the FFmpeg tree from this KiteFFmpeg version's recipe.",
    ),
)

package io.github.yuroyami.kiteffmpeg

/**
 * When [frame] starts, counted from the start of the content, or null when it has no time (#495). This
 * is the time that [MediaSource.seekMicros], [MediaSource.extractFrame], [FrameExtractor.extract] and the
 * trim of [Transcoder.transcode] and [Remuxer.remux] take. The frame's own [FrameInfo.pts] includes
 * [MediaSource.startTimeMicros], which is about 1.4 seconds in many MPEG-TS files.
 *
 * [frame] has to come from this source, because every source starts at its own time.
 */
@Throws(IllegalStateException::class)
public fun MediaSource.positionMicros(frame: Frame): Long? =
    relativeMicros(frame.info, startTimeMicros)

/** When [chapter] of this source starts, counted from the start of the content, as for a frame (#495). */
public fun MediaSource.positionMicros(chapter: Chapter): Long = chapter.startMicros - startTimeMicros

/** When [frame] of this source starts, counted from the start of the content, or null when it has no time. */
@Throws(IllegalStateException::class)
public fun AsyncMediaSource.positionMicros(frame: AsyncFrame): Long? =
    relativeMicros(frame.info, info.startTimeMicros)

/** When [chapter] of this source starts, counted from the start of the content. */
public fun AsyncMediaSource.positionMicros(chapter: Chapter): Long = chapter.startMicros - info.startTimeMicros

private fun relativeMicros(frame: FrameInfo, startMicros: Long): Long? =
    if (frame.hasPts) rescaleQ(frame.pts, frame.timeBase, Rational.Microseconds) - startMicros else null

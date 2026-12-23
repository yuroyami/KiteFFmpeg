package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.Atempo
import io.github.yuroyami.kiteffmpeg.dsl.AudioFilterBuilder
import io.github.yuroyami.kiteffmpeg.dsl.FilterChain
import io.github.yuroyami.kiteffmpeg.dsl.RateControl
import io.github.yuroyami.kiteffmpeg.dsl.VideoEncoderTuning
import io.github.yuroyami.kiteffmpeg.dsl.VideoFilterBuilder
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Kotlin/Native gives Swift an error only for an exception that `@Throws` names, and ends the app for any
 * other (#519). The annotation becomes the `throws` clause of the JVM method, which this reads.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class ThrowsClauseTest {
    private val refused = IllegalArgumentException::class
    private val state = IllegalStateException::class
    private val ffmpeg = FFmpegException::class

    /** The public functions called [name] of [owner], and no accessor, bridge or `$default`. */
    private fun functions(owner: Class<*>, name: String): List<Method> =
        owner.declaredMethods.filter { it.name.substringBefore('-') == name && Modifier.isPublic(it.modifiers) && !it.isSynthetic }

    private fun assertNames(what: String, found: List<Executable>, vararg types: KClass<out Throwable>) {
        assertTrue(found.isNotEmpty(), "$what is there")
        for (function in found) for (type in types) {
            assertTrue(type.java in function.exceptionTypes, "$function names ${type.simpleName}")
        }
    }

    private fun assertNames(owner: KClass<*>, name: String, vararg types: KClass<out Throwable>) =
        assertNames("${owner.simpleName}.$name", functions(owner.java, name), *types)

    private fun assertConstructorNames(owner: KClass<*>, vararg types: KClass<out Throwable>) =
        assertNames(owner.simpleName!!, owner.java.constructors.filter { !it.isSynthetic }, *types)

    @Test
    fun aRefusedValueIsNamed() {
        assertNames(Transcoder::class, "transcode", ffmpeg, refused)
        assertNames(Remuxer::class, "remux", ffmpeg, refused)
        assertNames(FilterChain::class, "requireAvailable", ffmpeg)
        assertConstructorNames(Atempo::class, refused)
        assertConstructorNames(RateControl.ConstantQuality::class, refused)
        assertConstructorNames(DecodeOptions::class, refused)
        assertConstructorNames(Resampler::class, ffmpeg)
        assertNames(VideoFilterBuilder::class, "raw", refused)
        assertNames(AudioFilterBuilder::class, "atempo", refused)
        assertNames(Rational.Companion::class, "invoke", refused, ArithmeticException::class)
        assertNames(Rational::class, "times", ArithmeticException::class)
        assertNames(VideoEncoderTuning::class, "compile", refused)
        assertNames(MediaSource::class, "openPacketReader", refused, state)
        assertNames(MediaSource::class, "openSubtitleDecoder", ffmpeg, refused, state)
        assertNames(StreamDecoder::class, "send", ffmpeg, state)
        assertNames(FilterGraph::class, "feedInput", ffmpeg, refused, state)
        assertNames(DolbyVisionComposition::class, "composeRows", ffmpeg, state)
        assertNames(DolbyVisionComposition::class, "finish", state)
        assertNames(CopyStream::class, "write", ffmpeg, state)
        assertNames(Packet::class, "copyInto", state, IndexOutOfBoundsException::class)
    }

    @Test
    fun theFunctionsOutsideAClassNameTheirsToo() {
        fun file(name: String) = Class.forName("io.github.yuroyami.kiteffmpeg.${name}Kt")
        for (name in listOf("buildVideo", "buildAudio")) assertNames(name, functions(file("FilterGraph"), name), ffmpeg, refused)
        assertNames("openFrameExtractor", functions(file("FrameExtractor"), "openFrameExtractor"), ffmpeg, refused, state)
        for (name in listOf("copyPictureInto", "convertTo")) assertNames(name, functions(file("FramePicture"), name), ffmpeg, state)
        for (name in listOf("copySamplesInto", "copyChannelInto")) assertNames(name, functions(file("FrameSamples"), name), ffmpeg, state)
    }

    /** A call on something closed is an [IllegalStateException] everywhere. */
    @Test
    fun everyFunctionOfSomethingThatClosesNamesTheClosedState() {
        val owners = listOf(
            MediaSource::class, Frame::class, Packet::class, PacketReader::class, StreamDecoder::class, SubtitleDecoder::class,
            ClosedCaptionDecoder::class, FilterGraph::class, MediaSink::class, CopyStream::class, VideoEncoder::class, AudioEncoder::class,
            Resampler::class, FrameExtractor::class, DolbyVisionComposition::class, AsyncMediaRuntime::class, AsyncMediaSource::class,
            AsyncPacketReader::class, AsyncPacket::class, AsyncStreamDecoder::class, AsyncSubtitleDecoder::class, AsyncFrame::class,
            AsyncFrameExtractor::class,
        )
        // These work on something closed, or give a flow that fails when it is collected.
        val exempt = setOf("close", "interrupt", "cancelRead", "decodedFrames", "decodeStreams", "toString", "equals", "hashCode")
        val silent = owners.flatMap { owner ->
            val declared = owner.java.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
            val names = declared.map { it.name.substringBefore('-') }.toSet()
            declared.filter { method ->
                val name = method.name.substringBefore('-')
                val internal = '$' in method.name
                val getter = Regex("(get|is|has)[A-Z].*").matches(name)
                val setter = name.startsWith("set") && ("get" + name.drop(3) in names || "is" + name.drop(3) in names)
                !internal && !getter && !setter && name !in exempt && state.java !in method.exceptionTypes
            }.map { "${owner.simpleName}.${it.name}" }
        }
        assertEquals(emptyList(), silent)
    }
}

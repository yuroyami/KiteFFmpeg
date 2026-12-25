package io.github.yuroyami.kiteffmpeg

/**
 * Streams of a container that belong together (#545), such as the parts of an immersive sound track or the tiles of a
 * photo. [MediaSource.streamGroups] lists them. Most files have none.
 *
 * A group is not a [Program]: the streams of a programme are a picture and a sound that play side by side, and the
 * streams of a group are pieces of one thing.
 */
public class StreamGroup internal constructor(
    /** The place of the group in [MediaSource.streamGroups]. */
    public val index: Int,
    /** The number that the container gives the group. Groups of two kinds can have the same one. */
    public val id: Long,
    /** What the streams make up together. */
    public val kind: StreamGroupKind,
    /** The [StreamInfo.index] of each stream of the group, in the order that the container lists them. */
    public val streamIndices: List<Int>,
    /** The [index] of each group that this group is made of. Empty for a mix, whose elements name their parts by [id]. */
    public val groupIndices: List<Int>,
    /** The part of the sound scene that the streams hold, for [StreamGroupKind.AudioElement], and null otherwise. */
    public val audioElement: IamfAudioElement?,
    /** The mix, for [StreamGroupKind.MixPresentation], and null otherwise. [MediaSource.decodedMix] plays it. */
    public val mixPresentation: IamfMixPresentation?,
    internal val gainMapLink: GainMapLink?,
) {
    private val parts get() = listOf(index, id, kind, streamIndices, groupIndices, audioElement, mixPresentation, gainMapLink)

    override fun equals(other: Any?): Boolean = other is StreamGroup && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String =
        "StreamGroup(index=$index, id=$id, kind=$kind, streamIndices=$streamIndices, groupIndices=$groupIndices, " +
            "audioElement=$audioElement, mixPresentation=$mixPresentation)"
}

/** What the streams of a [StreamGroup] make up together. */
public enum class StreamGroupKind {
    /** One part of an IAMF sound scene, such as a bed of loudspeaker channels; see [StreamGroup.audioElement]. */
    AudioElement,

    /** A way to mix audio elements into one sound; see [StreamGroup.mixPresentation]. */
    MixPresentation,

    /** The tiles of one picture, as an HEIC photo has them. */
    TileGrid,

    /** A picture and the stream that enhances it with LCEVC. */
    Lcevc,

    /** A track and the tracks that it refers to. */
    TrackReference,

    /** The two layers of a Dolby Vision picture. */
    DolbyVision,

    /** A picture and the map that raises its brightness on an HDR screen. [MediaSource.gainMap] reads it. */
    GainMap,

    /** A picture and the stream that holds its transparency. */
    Alpha,

    /** A kind that this version has no name for. */
    Other,
}

/**
 * One part of an IAMF sound scene (#545): either a bed of loudspeaker channels, which can come in several [layers]
 * from small to large, or a sphere of sound around the listener, which has an [ambisonicsOrder].
 */
public class IamfAudioElement internal constructor(
    /**
     * The channel layouts that the element can be played as, from the smallest to the largest. Each layer adds streams
     * to those of the layer before. A sphere of sound has one layer, whose layout names its ambisonic channels.
     */
    public val layers: List<IamfLayer>,
    /** The order of the ambisonics, from 0 on, or null for a bed of loudspeaker channels. */
    public val ambisonicsOrder: Int?,
    internal val coding: ElementCoding,
) {
    private val parts get() = listOf(layers, ambisonicsOrder, coding)

    override fun equals(other: Any?): Boolean = other is IamfAudioElement && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String = "IamfAudioElement(layers=$layers, ambisonicsOrder=$ambisonicsOrder)"
}

/** One channel layout that an [IamfAudioElement] can be played as. */
public class IamfLayer internal constructor(
    /** The name of the layout as FFmpeg writes it, such as `5.1.4`. */
    public val channelLayout: String,
    /** The speakers as a native channel mask, or null when no mask describes the layout, as for ambisonics. */
    public val channelLayoutMask: Long?,
    /** How many channels the layout has. */
    public val channels: Int,
    internal val coding: LayerCoding,
) {
    private val parts get() = listOf(channelLayout, channelLayoutMask, channels, coding)

    override fun equals(other: Any?): Boolean = other is IamfLayer && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String =
        "IamfLayer(channelLayout=$channelLayout, channelLayoutMask=$channelLayoutMask, channels=$channels)"
}

/** A way to mix the audio elements of an IAMF track into one sound (#545), such as "Stadium" or "Commentary only". */
public class IamfMixPresentation internal constructor(
    /** The name of the mix in each language, by the language tag, such as `en-us`. */
    public val annotations: Map<String, String>,
    /** The parts of the mix, which sound together. */
    public val submixes: List<IamfSubmix>,
) {
    private val parts get() = listOf(annotations, submixes)

    override fun equals(other: Any?): Boolean = other is IamfMixPresentation && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String = "IamfMixPresentation(annotations=$annotations, submixes=$submixes)"
}

/** One part of an [IamfMixPresentation]. */
public class IamfSubmix internal constructor(
    /** The audio elements of this part. */
    public val elements: List<IamfSubmixElement>,
    /** The gain of the whole part in decibels. The track can change it while it plays. */
    public val gainDb: Float,
    /** How loud this part is in each layout that its author measured. */
    public val loudness: List<IamfLoudness>,
    internal val gainParameter: GainParameter?,
) {
    private val parts get() = listOf(elements, gainDb, loudness, gainParameter)

    override fun equals(other: Any?): Boolean = other is IamfSubmix && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String = "IamfSubmix(elements=$elements, gainDb=$gainDb, loudness=$loudness)"
}

/** An audio element as a part of an [IamfSubmix]. */
public class IamfSubmixElement internal constructor(
    /** The [StreamGroup.id] of the audio element. */
    public val elementId: Long,
    /** The gain of the element in decibels. The track can change it while it plays. */
    public val gainDb: Float,
    /** The name of the element in this mix, by the language tag. */
    public val annotations: Map<String, String>,
    /** Whether the author wants the element rendered for the two ears on headphones, instead of played as stereo. */
    public val isBinauralOnHeadphones: Boolean,
    internal val gainParameter: GainParameter?,
) {
    private val parts get() = listOf(elementId, gainDb, annotations, isBinauralOnHeadphones, gainParameter)

    override fun equals(other: Any?): Boolean = other is IamfSubmixElement && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String =
        "IamfSubmixElement(elementId=$elementId, gainDb=$gainDb, annotations=$annotations, " +
            "isBinauralOnHeadphones=$isBinauralOnHeadphones)"
}

/** How loud an [IamfSubmix] is when it plays in one channel layout, as its author measured it. */
public class IamfLoudness internal constructor(
    /** The name of the layout as FFmpeg writes it, such as `stereo` or `binaural`. */
    public val channelLayout: String,
    /** The speakers as a native channel mask, or null when no mask describes the layout. */
    public val channelLayoutMask: Long?,
    /** The integrated loudness in LKFS. */
    public val integratedLufs: Float,
    /** The highest sample in dBFS. */
    public val digitalPeakDbfs: Float,
    /** The true peak in dBFS, or null when the file does not state it. */
    public val truePeakDbfs: Float?,
    /** The loudness of the dialogue in LKFS, or null when the file does not state it. */
    public val dialogueLufs: Float?,
    /** The loudness of the album in LKFS, or null when the file does not state it. */
    public val albumLufs: Float?,
) {
    private val parts
        get() = listOf(channelLayout, channelLayoutMask, integratedLufs, digitalPeakDbfs, truePeakDbfs, dialogueLufs, albumLufs)

    override fun equals(other: Any?): Boolean = other is IamfLoudness && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String =
        "IamfLoudness(channelLayout=$channelLayout, channelLayoutMask=$channelLayoutMask, integratedLufs=$integratedLufs, " +
            "digitalPeakDbfs=$digitalPeakDbfs, truePeakDbfs=$truePeakDbfs, dialogueLufs=$dialogueLufs, albumLufs=$albumLufs)"
}

/** What the renderer needs to know of an element besides its layouts. Parameter numbers are null where there is none. */
internal data class ElementCoding(
    val defaultWeight: Int,
    val defaultDemixing: Int?,
    val demixingParameter: Long?,
    val reconGainParameter: Long?,
)

/** The parameter that changes a gain, with the lengths of its parts in every unit when the definition states them. */
internal data class GainParameter(val id: Long, val durations: List<Int>)

/** What the renderer needs to know of a layer besides its layout. */
internal data class LayerCoding(
    val hasReconGain: Boolean,
    /** The channels that [gainDb] is for: 32 left, 16 right, 8 left surround, 4 right surround, 2 top left, 1 top right. */
    val gainFlags: Int,
    val gainDb: Float,
    /** For each ambisonic channel the coded channel that holds it, or empty when a matrix makes them. */
    val ambisonicChannels: List<Int>,
    /** For each coded channel its level in every ambisonic channel. */
    val matrix: List<Float>,
)

/** Reads what `ffkmp_fmt_stream_groups` writes. */
internal fun streamGroupsOf(bytes: ByteArray?): List<StreamGroup> {
    val from = SceneBytes(bytes ?: return emptyList())
    return List(from.int()) { index ->
        val id = from.long()
        val type = from.int()
        val entries = List(from.int()) { (from.int() == 1) to from.int() }
        StreamGroup(
            index = index,
            id = id,
            kind = StreamGroupKind.entries.getOrElse(type - 1) { StreamGroupKind.Other },
            streamIndices = entries.filterNot { it.first }.map { it.second },
            groupIndices = entries.filter { it.first }.map { it.second },
            audioElement = if (type == 1) from.element() else null,
            mixPresentation = if (type == 2) from.mix() else null,
            gainMapLink = if (type == 7) GainMapLink(from.int(), from.int(), from.list { from.int().toByte() }) else null,
        )
    }
}

private fun SceneBytes.element(): IamfAudioElement {
    val isScene = int() == 1
    val coding = ElementCoding(int(), int().takeIf { it >= 0 }, parameter(), parameter())
    val layers = List(int()) {
        val (channels, mask, name) = layout()
        val flags = int()
        val gainFlags = int()
        val gain = decibels()
        int()
        IamfLayer(name, mask, channels, LayerCoding(flags and 1 != 0, gainFlags, gain, list { int() }, list { int() / 32768f }))
    }
    val channels = layers.firstOrNull()?.channels ?: 0
    val order = if (isScene) (0..14).firstOrNull { (it + 1) * (it + 1) >= channels } else null
    return IamfAudioElement(layers, order, coding)
}

private fun SceneBytes.mix(): IamfMixPresentation = IamfMixPresentation(
    annotations = tags(),
    submixes = list {
        val gain = decibels()
        val parameter = gainParameter()
        val elements = list {
            val id = int().toUInt().toLong()
            val level = decibels()
            val changes = gainParameter()
            val binaural = int() == 1
            IamfSubmixElement(id, level, tags(), binaural, changes)
        }
        val loudness = list {
            int()
            val (_, mask, name) = layout()
            val values = List(5) { (int() != 0) to decibels() }.map { (stated, value) -> value.takeIf { stated } }
            IamfLoudness(name, mask, values[0] ?: 0f, values[1] ?: 0f, values[2], values[3], values[4])
        }
        IamfSubmix(elements, gain, loudness, parameter)
    },
)

/** Little-endian values one behind the other, as `helpers_scene.c` writes them. */
internal class SceneBytes(private val bytes: ByteArray) {
    private var at = 0

    fun int(): Int {
        var value = 0
        for (i in 0 until 4) value = value or ((bytes[at + i].toInt() and 0xFF) shl (8 * i))
        at += 4
        return value
    }

    fun long(): Long = int().toUInt().toLong() or (int().toLong() shl 32)

    fun text(): String {
        val length = int()
        return bytes.decodeToString(at, at + length).also { at += length }
    }

    /** A value with 8 bits behind the point. */
    fun decibels(): Float = int() / 256f

    /** The number of a parameter, or null for none. A number that fills its 32 bits is no number that a file uses. */
    fun parameter(): Long? = int().takeIf { it != -1 }?.toUInt()?.toLong()

    fun gainParameter(): GainParameter? {
        val id = parameter()
        val durations = list { int() }
        return id?.let { GainParameter(it, durations) }
    }

    fun tags(): Map<String, String> = list { text() to text() }.toMap()

    fun layout(): Triple<Int, Long?, String> {
        val channels = int()
        val mask = long()
        return Triple(channels, mask.takeIf { it != 0L }, text())
    }

    inline fun <T> list(item: () -> T): List<T> = List(int()) { item() }
}

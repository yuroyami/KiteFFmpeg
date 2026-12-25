package io.github.yuroyami.kiteffmpeg

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Puts the parts of an IAMF sound scene together (#545), after the specification "Immersive Audio Model and Formats" of
 * the Alliance for Open Media. FFmpeg decodes the streams and reads the parameters, and does nothing with them.
 *
 * The rules in one breath: a bed can come in layers, and a stream of a larger layer replaces a speaker, whose sound is
 * then taken out of the mixed channel of the smaller layer. The result is brought to the wanted speakers with the
 * levels of FFmpeg's own resampler, and a sphere of sound with a decoder of ours. Then come the gains of the mix.
 */

/** The bits of a native channel mask. */
internal object Speaker {
    const val FL = 0
    const val FR = 1
    const val FC = 2
    const val LFE = 3
    const val BL = 4
    const val BR = 5
    const val SL = 9
    const val SR = 10
    const val TFL = 12
    const val TFR = 14
    const val TBL = 15
    const val TBR = 17
    const val LFE2 = 35
    const val BINAURAL_LEFT = 61
    const val BINAURAL_RIGHT = 62

    /** The pairs in the order that their streams have in a layer. The two beside the centre come first in 9.1.6. */
    val pairs = listOf(6 to 7, FL to FR, SL to SR, BL to BR, TFL to TFR, 36 to 37, TBL to TBR)

    /** Every speaker above the ear. */
    private val top = setOf(11, 12, 13, 14, 15, 16, 17, 36, 37)

    fun of(mask: Long): List<Int> = (0 until 63).filter { mask shr it and 1L == 1L }

    /** How many speakers of [mask] are around the listener, how many play the lowest sounds and how many are above. */
    fun shape(mask: Long): Triple<Int, Int, Int> {
        val all = of(mask)
        val high = all.count { it in top }
        val low = all.count { it == LFE || it == LFE2 }
        return Triple(all.size - high - low, low, high)
    }
}

/** A parameter that a packet carries, with its number and how many of its ticks make a second. */
internal class SceneParameter(val id: Long, val rate: Int, val blocks: List<Block>) {
    sealed class Block { abstract val duration: Int }

    data class Gain(
        override val duration: Int, val animation: Int, val start: Float, val end: Float, val control: Float, val controlTime: Float,
    ) : Block()

    class Demixing(override val duration: Int, val mode: Int) : Block()

    /** The gains by layer and channel, from 0 to 255. */
    class Recon(override val duration: Int, val gains: List<IntArray>) : Block()

    /** The same with the lengths of [durations], which its definition states for all units, when it brings none itself. */
    fun lasting(durations: List<Int>): SceneParameter =
        if (durations.size != blocks.size || blocks.none { it.duration == 0 }) this else {
            SceneParameter(id, rate, blocks.zip(durations) { block, duration -> if (block is Gain) block.copy(duration = duration) else block })
        }

    companion object {
        const val KINDS = 3

        /** Reads what `ffkmp_packet_scene_parameter` writes for [kind]. */
        fun read(kind: Int, bytes: ByteArray): SceneParameter {
            val from = SceneBytes(bytes)
            return SceneParameter(from.int().toUInt().toLong(), from.int(), from.list {
                val duration = from.int()
                when (kind) {
                    0 -> Gain(duration, from.int(), from.decibels(), from.decibels(), from.decibels(), from.decibels())
                    1 -> Demixing(duration, from.int())
                    else -> Recon(duration, List(6) { IntArray(12) { from.int() } })
                }
            })
        }
    }
}

/**
 * The gain of [parameter] in decibels, [time] ticks after the start of its blocks, or [otherwise] where they say nothing.
 */
internal fun gainAt(parameter: SceneParameter?, time: Double, otherwise: Float): Float {
    var from = 0.0
    for (block in parameter?.blocks.orEmpty()) {
        block as SceneParameter.Gain
        if (time < from + block.duration) {
            val place = (time - from) / block.duration
            return when {
                block.animation == 0 -> block.start
                // A curve whose control point has the time 0 is a line too, and the value of that point means nothing.
                block.animation == 1 || block.controlTime == 0f -> block.start + (block.end - block.start) * place.toFloat()
                else -> {
                    // A curve over one control point, whose time is not even, so the place on it comes first.
                    val middle = block.controlTime.toDouble()
                    val square = 1 - 2 * middle
                    val on = if (square == 0.0) place else (sqrt(middle * middle + square * place) - middle) / square
                    ((1 - on) * (1 - on) * block.start + 2 * (1 - on) * on * block.control + on * on * block.end).toFloat()
                }
            }
        }
        from += block.duration
    }
    return otherwise
}

internal fun decibelsToLevel(decibels: Float): Float = if (decibels == 0f) 1f else 10f.pow(decibels / 20f)

/** One stretch of the track, which every stream has one packet for, with what those packets carry. */
internal class SceneUnit(
    /** The time of its packets. */
    val stated: Long,
) {
    /** Where its sound starts, which a coarse clock states only nearly. */
    var start: Long = stated
    val parameters = HashMap<Long, SceneParameter>()
}

/** Brings one audio element to the speakers of [outputMask]. */
internal class ElementRenderer(
    element: IamfAudioElement,
    outputMask: Long,
    /** How many samples the gains of two units take to run into each other. */
    private val overlap: Int,
    levels: (from: Long, to: Long) -> FloatArray,
) {
    private val outputs = Speaker.of(outputMask).size

    /** The layer that is played. The streams of the layers behind it are not needed. */
    private val target: Int = if (element.ambisonicsOrder != null) 0 else layerFor(element.layers, outputMask)
    private val bed: Bed? = if (element.ambisonicsOrder != null) null else Bed(element, target)
    private val sphere: Sphere? = element.ambisonicsOrder?.let { Sphere(element.layers[0], it, outputMask) }

    /** How many channels the streams of the element must give. */
    val codedChannels: Int = bed?.coded?.size ?: sphere!!.codedChannels

    /** For each output channel the level of every channel that [bed] or [sphere] makes. */
    private val mix: Array<FloatArray> = if (sphere != null) sphere.speakers else {
        val own = bed!!.speakers
        // The resampler mixes nothing without a front, so a bed that is only the surround gets a silent one.
        val from = own.fold(if (own.any { it <= Speaker.FC }) 0L else 3L) { mask, speaker -> mask or (1L shl speaker) }
        val all = Speaker.of(from)
        val table = levels(from, outputMask)
        Array(outputs) { out -> FloatArray(own.size) { table[out * all.size + all.indexOf(own[it])] } }
    }

    /** Takes in [unit], which comes behind the one that [enter] took before. */
    fun enter(unit: SceneUnit) {
        bed?.enter(unit)
    }

    /**
     * Adds [count] samples of the element to [into], starting [offset] samples after the start of [unit]. [coded] has the
     * samples of each coded channel, and [gain] the level of each sample.
     */
    fun render(unit: SceneUnit, offset: Int, coded: List<FloatArray>, count: Int, gain: FloatArray, into: Array<FloatArray>) {
        val channels = bed?.assemble(unit, offset, coded, count, overlap) ?: sphere!!.assemble(coded, count)
        for ((out, levels) in mix.withIndex()) {
            val sum = into[out]
            for ((channel, level) in levels.withIndex()) {
                if (level == 0f) continue
                val samples = channels[channel]
                for (i in 0 until count) sum[i] += samples[i] * level * gain[i]
            }
        }
    }

    companion object {
        /** The layer that fits [outputMask]: the same speakers, else the smallest one that has as many everywhere, else the largest. */
        fun layerFor(layers: List<IamfLayer>, outputMask: Long): Int {
            layers.indexOfFirst { it.channelLayoutMask == outputMask }.let { if (it >= 0) return it }
            val (around, low, above) = Speaker.shape(outputMask)
            return layers.indices.firstOrNull {
                val (x, y, z) = Speaker.shape(layers[it].channelLayoutMask ?: 0L)
                x >= around && y >= low && z >= above
            } ?: layers.lastIndex
        }
    }
}

/** A bed of loudspeaker channels, played as its layer [target]. */
private class Bed(private val element: IamfAudioElement, private val target: Int) {
    private class Layout(mask: Long) {
        val around: Int
        val low: Int
        val above: Int
        val speakers: List<Int> = Speaker.of(mask)

        init {
            val (x, y, z) = Speaker.shape(mask)
            around = x
            low = y
            above = z
        }
    }

    private val layouts = element.layers.take(target + 1).map { Layout(it.channelLayoutMask ?: 0L) }

    /** The name of each coded channel. The number in a name tells the layouts apart that a mixed channel belongs to. */
    val coded: List<String> = buildList {
        for ((index, layout) in layouts.withIndex()) addAll(if (index == 0) first(layout) else added(layouts[index - 1], layout))
    }

    /** The level of each coded channel, which its encoder turned down to have room for the mix. A single layer has none. */
    private val levels: FloatArray = buildList {
        for ((index, layout) in layouts.withIndex()) {
            val names = if (index == 0) first(layout) else added(layouts[index - 1], layout)
            val coding = element.layers[index].coding
            for (name in names) add(if (element.layers.size > 1 && coding.gainFlags and flagOf(name) != 0) decibelsToLevel(coding.gainDb) else 1f)
        }
    }.toFloatArray()

    private val playsBinaural = Speaker.BINAURAL_LEFT in layouts.last().speakers

    /** The speaker of each channel that [assemble] gives. */
    val speakers: List<Int> = if (playsBinaural) listOf(Speaker.FL, Speaker.FR) else layouts.last().speakers

    /** Whether the sound of a speaker comes out of a mixed channel in the layer that is played. */
    private val isLayered = target > 0

    /** What holds for one unit. */
    private class State(val demixing: Demixing, val weight: Float, val gainsBefore: FloatArray?, val gains: FloatArray?)

    private val states = HashMap<SceneUnit, State>()
    private var weightIndex = 0
    private var smoothed = FloatArray(RECON_CHANNELS) { 1f }

    fun enter(unit: SceneUnit) {
        if (!isLayered) return
        val coding = element.coding
        val block = unit.parameters[coding.demixingParameter]?.blocks?.firstOrNull() as? SceneParameter.Demixing
        val demixing = Demixing.entries.getOrNull(block?.mode ?: coding.defaultDemixing ?: 0) ?: Demixing.Mode0
        val weight = if (block == null) WEIGHTS.getOrElse(coding.defaultWeight) { 0f } else {
            weightIndex = (weightIndex + demixing.weightStep).coerceIn(0, WEIGHTS.lastIndex)
            WEIGHTS[weightIndex]
        }
        val recon = unit.parameters[coding.reconGainParameter]?.blocks?.firstOrNull() as? SceneParameter.Recon
        val before = smoothed
        if (element.layers[target].coding.hasReconGain) {
            smoothed = FloatArray(RECON_CHANNELS) {
                val stated = recon?.gains?.get(target)?.get(it) ?: 255
                // FFmpeg reads the flags of these gains wrong from the rear speakers on, and gives 0 for one that it lost.
                val gain = if (stated == 0 && it >= FIRST_REAR) 1f else stated / 255f
                gain * SMOOTHING + before[it] * (1 - SMOOTHING)
            }
        }
        val changes = before.any { it != 1f } || smoothed.any { it != 1f }
        states.keys.removeAll { it.start < unit.start - 8L * MOST_UNIT_SAMPLES }
        states[unit] = State(demixing, weight, before.takeIf { changes }, smoothed.takeIf { changes })
    }

    /** The samples of [speakers], out of the samples of the [coded] channels. */
    fun assemble(unit: SceneUnit, offset: Int, samples: List<FloatArray>, count: Int, overlap: Int): List<FloatArray> {
        val leveled = samples.mapIndexed { i, one -> if (levels[i] == 1f) one else FloatArray(count) { one[it] * levels[i] } }
        if (!isLayered) {
            if (playsBinaural) return leveled
            return speakers.map { leveled[coded.indexOf(nameOf(it))] }
        }
        val known = HashMap<String, FloatArray>()
        for ((i, name) in coded.withIndex()) known[name] = leveled[i]
        val state = states[unit] ?: State(Demixing.Mode0, 0f, null, null)
        val sent = known.keys.toSet()
        val layout = layouts.last()
        return speakers.map { speaker ->
            val name = nameIn(layout, speaker)
            val sound = demix(name, known, state, count)
            val bit = RECON_ORDER.indexOf(speaker)
            if (state.gains == null || name in sent || bit < 0) sound else {
                val old = state.gainsBefore!![bit]
                val new = state.gains[bit]
                FloatArray(count) { i ->
                    val at = offset + i
                    // Half of a Hann window leads from the gain of the unit before to this one.
                    val share = if (at >= overlap) 1f else 0.5f - 0.5f * cos(2 * PI * at / (2 * overlap - 1)).toFloat()
                    sound[i] * (old * (1 - share) + new * share)
                }
            }
        }
    }

    /** The sound of the channel [name], which was either sent or is what is left of a mixed channel without the ones that were. */
    private fun demix(name: String, known: HashMap<String, FloatArray>, state: State, count: Int): FloatArray {
        known[name]?.let { return it }
        fun of(other: String) = demix(other, known, state, count)
        val mode = state.demixing
        val side = name.first()
        val result = when (if (name == "L2") "" else name.drop(1)) {
            "2" -> {
                val mono = of("M1")
                val other = of("L2")
                FloatArray(count) { 2 * mono[it] - other[it] }
            }
            "3" -> {
                val mixed = of("${side}2")
                val center = of("C")
                FloatArray(count) { mixed[it] - 0.707f * center[it] }
            }
            "s5" -> {
                val mixed = of("${side}3")
                val front = of("${side}5")
                FloatArray(count) { (mixed[it] - front[it]) / mode.delta }
            }
            "b7" -> {
                val mixed = of("${side}s5")
                val beside = of("${side}s7")
                FloatArray(count) { (mixed[it] - mode.alpha * beside[it]) / mode.beta }
            }
            "t2" -> {
                val mixed = of("${side}t3")
                val front = of("${side}3")
                val wide = of("${side}5")
                FloatArray(count) { mixed[it] - state.weight * (front[it] - wide[it]) }
            }
            "tb4" -> {
                val mixed = of("${side}t2")
                val ahead = of("${side}t4")
                FloatArray(count) { (mixed[it] - ahead[it]) / mode.gamma }
            }
            else -> throw FFmpegException(FFmpegError.InvalidData(0, "The layers of an audio element do not add up: nothing holds the channel $name"))
        }
        known[name] = result
        return result
    }

    private companion object {
        const val RECON_CHANNELS = 12

        /** The place of the left rear speaker in [RECON_ORDER]. */
        const val FIRST_REAR = 7

        /** 2 / (N + 1) for the seven units that the specification recommends. */
        const val SMOOTHING = 0.25f

        /** No codec of the format puts more samples into a packet. */
        const val MOST_UNIT_SAMPLES = 65536

        val RECON_ORDER = with(Speaker) { listOf(FL, FC, FR, SL, SR, TFL, TFR, BL, BR, TBL, TBR, LFE) }

        val WEIGHTS = floatArrayOf(0f, 0.0179f, 0.0391f, 0.0658f, 0.1038f, 0.25f, 0.3962f, 0.4342f, 0.4609f, 0.4821f, 0.5f)

        /** The coded channels of the first layer: the pairs, then the rest. */
        fun first(layout: Layout): List<String> {
            if (Speaker.BINAURAL_LEFT in layout.speakers) return listOf("L2", "R2")
            if (layout.around == 1 && layout.speakers == listOf(Speaker.FC)) return listOf("M1")
            val paired = Speaker.pairs.filter { it.first in layout.speakers && it.second in layout.speakers }.flatMap { listOf(it.first, it.second) }
            return (paired + (layout.speakers - paired.toSet()).sortedBy { it == Speaker.LFE || it == Speaker.LFE2 }).map { nameIn(layout, it) }
        }

        /** What [layout] adds to the layer [before] it. */
        fun added(before: Layout, layout: Layout): List<String> = buildList {
            fun crosses(count: Int) = before.around < count && layout.around >= count
            if (crosses(5)) addAll(listOf("L5", "R5"))
            if (crosses(7)) addAll(listOf("Ls7", "Rs7"))
            if (layout.above > before.above) {
                add(nameIn(layout, Speaker.TFL))
                add(nameIn(layout, Speaker.TFR))
                if (before.above == 0 && layout.above == 4) addAll(listOf("Ltb4", "Rtb4"))
            }
            if (crosses(3)) add("C")
            if (layout.low > before.low) add("E")
            if (crosses(2)) add("L2")
        }

        /** The name of [speaker] in a [layout] of the family that layers come from. Any other speaker has its number. */
        fun nameIn(layout: Layout, speaker: Int): String {
            val front = when {
                layout.around >= 5 -> "5"
                layout.around == 3 -> "3"
                else -> "2"
            }
            val top = when {
                layout.above == 4 -> "4"
                layout.around == 3 -> "3"
                else -> "2"
            }
            val beside = if (layout.around >= 7) "7" else "5"
            return when (speaker) {
                Speaker.FL -> "L$front"
                Speaker.FR -> "R$front"
                Speaker.FC -> if (layout.around == 1) "M1" else "C"
                Speaker.LFE -> "E"
                Speaker.SL -> "Ls$beside"
                Speaker.SR -> "Rs$beside"
                Speaker.BL -> "Lb7"
                Speaker.BR -> "Rb7"
                Speaker.TFL -> "Lt$top"
                Speaker.TFR -> "Rt$top"
                Speaker.TBL -> "Ltb4"
                Speaker.TBR -> "Rtb4"
                else -> "$speaker"
            }
        }

        /** The bit of [LayerCoding.gainFlags] for the coded channel [name]. */
        fun flagOf(name: String): Int = when {
            name.startsWith("Ltb") || name.startsWith("Rtb") -> 0
            name == "M1" -> 32
            name.startsWith("Ls") -> 8
            name.startsWith("Rs") -> 4
            name.startsWith("Lt") -> 2
            name.startsWith("Rt") -> 1
            name.startsWith("Lb") || name.startsWith("Rb") -> 0
            name.startsWith("L") -> 32
            name.startsWith("R") -> 16
            else -> 0
        }
    }

    private fun nameOf(speaker: Int) = nameIn(layouts.last(), speaker)
}

/** The levels that the larger layouts were mixed down with. */
private enum class Demixing(val alpha: Float, val beta: Float, val gamma: Float, val delta: Float, val weightStep: Int) {
    Mode0(1f, 1f, 0.707f, 0.707f, -1),
    Mode1(0.707f, 0.707f, 0.707f, 0.707f, -1),
    Mode2(1f, 0.866f, 0.866f, 0.866f, -1),
    Reserved3(1f, 1f, 0.707f, 0.707f, 0),
    Mode4(1f, 1f, 0.707f, 0.707f, 1),
    Mode5(0.707f, 0.707f, 0.707f, 0.707f, 1),
    Mode6(1f, 0.866f, 0.866f, 0.866f, 1),
}

/**
 * A sphere of sound (ambisonics, in the channel order ACN with the normalization SN3D). The specification leaves the
 * decoder open. This one gives each speaker what the sphere holds in its direction, weighted for the narrowest sound
 * (max-rE), and as loud in sum as the sphere is on average. Two speakers get two cardioid microphones that look left
 * and right, and one gets what a microphone without a direction hears.
 */
internal class Sphere(private val layer: IamfLayer, order: Int, outputMask: Long) {
    private val channels = layer.channels
    private val mapping = layer.coding.ambisonicChannels
    private val matrix = layer.coding.matrix

    val codedChannels: Int = if (matrix.isNotEmpty()) matrix.size / channels else (mapping.filter { it < 255 }.maxOrNull() ?: -1) + 1

    /** For each output channel the level of every ambisonic channel. */
    val speakers: Array<FloatArray> = levelsOf(order, channels, outputMask)

    fun assemble(coded: List<FloatArray>, count: Int): List<FloatArray> = List(channels) { acn ->
        if (matrix.isEmpty()) coded.getOrNull(mapping[acn]) ?: FloatArray(count) else {
            val sum = FloatArray(count)
            for ((j, samples) in coded.withIndex()) {
                val level = matrix[j * channels + acn]
                if (level != 0f) for (i in 0 until count) sum[i] += samples[i] * level
            }
            sum
        }
    }

    companion object {
        /** For each output channel the level of every ambisonic channel. */
        fun levelsOf(order: Int, channels: Int, outputMask: Long): Array<FloatArray> {
            val all = Speaker.of(outputMask)
            val playing = all.filter { it != Speaker.LFE && it != Speaker.LFE2 }
            val used = when (playing.size) {
                1 -> 0
                2 -> minOf(order, 1)
                // An order needs about as many speakers as it has channels. With more, sounds between and behind the speakers fade away.
                else -> minOf(order, maxOf(1, sqrt(playing.size.toDouble()).toInt() - 1))
            }
            val weights = FloatArray(used + 1) { if (it == 0) 1f else if (playing.size == 2) 1f / 3 else legendre(it, cos(2.4068 / (used + 1.51))) }
            val loudness = sqrt(playing.size / weights.withIndex().sumOf { (l, g) -> (2 * l + 1) * g * g.toDouble() }) / playing.size
            return Array(all.size) { out ->
                FloatArray(channels) { acn ->
                    val l = sqrt(acn.toDouble()).toInt()
                    val direction = if (all[out] !in playing || l > used) null else direction(all[out], playing)
                    if (direction == null) 0f else {
                        (loudness * (2 * l + 1) * weights[l] * harmonic(l, acn - l * l - l, direction.first, direction.second)).toFloat()
                    }
                }
            }
        }

        /** Where a speaker stands, in radians: to the left, and up. */
        private fun direction(speaker: Int, playing: List<Int>): Pair<Double, Double> {
            val surround = if (Speaker.SL in playing && Speaker.BL in playing) null else 110
            val (left, up) = when (speaker) {
                Speaker.FL -> (if (playing.size == 2) 90 else 30) to 0
                Speaker.FR -> (if (playing.size == 2) -90 else -30) to 0
                Speaker.FC -> 0 to 0
                Speaker.BL -> (surround ?: 135) to 0
                Speaker.BR -> -(surround ?: 135) to 0
                6 -> 15 to 0
                7 -> -15 to 0
                8 -> 180 to 0
                Speaker.SL -> (surround ?: 90) to 0
                Speaker.SR -> -(surround ?: 90) to 0
                11 -> 0 to 90
                Speaker.TFL -> 45 to 45
                13 -> 0 to 45
                Speaker.TFR -> -45 to 45
                Speaker.TBL -> 135 to 45
                16 -> 180 to 45
                Speaker.TBR -> -135 to 45
                36 -> 90 to 45
                37 -> -90 to 45
                38 -> 0 to -30
                39 -> 45 to -30
                40 -> -45 to -30
                else -> 0 to 0
            }
            return left * PI / 180 to up * PI / 180
        }

        private fun legendre(l: Int, x: Double): Float = associated(l, 0, x).toFloat()

        /** The associated Legendre polynomial without the alternating sign. */
        private fun associated(l: Int, m: Int, x: Double): Double {
            var current = 1.0
            val across = sqrt(1 - x * x)
            for (i in 1..m) current *= (2 * i - 1) * across
            var before = 0.0
            for (n in m + 1..l) {
                val next = ((2 * n - 1) * x * current - (n + m - 1) * before) / (n - m)
                before = current
                current = next
            }
            return current
        }

        fun harmonic(l: Int, m: Int, left: Double, up: Double): Double {
            val size = if (m < 0) -m else m
            var norm = if (size == 0) 1.0 else 2.0
            for (i in l - size + 1..l + size) norm /= i
            return sqrt(norm) * associated(l, size, sin(up)) * if (m < 0) sin(size * left) else cos(size * left)
        }
    }
}

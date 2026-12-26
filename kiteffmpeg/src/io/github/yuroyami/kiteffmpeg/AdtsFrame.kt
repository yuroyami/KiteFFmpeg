package io.github.yuroyami.kiteffmpeg

/**
 * The header that an AAC packet has in MPEG-TS and in a raw `.aac` file (ADTS, ISO/IEC 13818-7). An MP4 keeps
 * the packets without it, and says once what it says.
 */
internal class AdtsFrame private constructor(
    /** How many bytes of the packet the header takes. */
    val headerSize: Int,
    /** The AudioSpecificConfig that says what the header says, or null when only the sound itself says how its channels lie. */
    val config: ByteArray?,
) {
    companion object {
        /** The header at the start of [packet], or null when there is none. */
        fun of(packet: ByteArray): AdtsFrame? {
            if (packet.size < 7) return null
            fun byte(at: Int): Int = packet[at].toInt() and 0xFF
            // Twelve set bits, and two that are 0 in every ADTS header.
            if (byte(0) != 0xFF || byte(1) and 0xF6 != 0xF0) return null
            val headerSize = if (byte(1) and 1 != 0) 7 else 9
            if (packet.size <= headerSize) return null
            val channels = (byte(2) and 1 shl 2) or (byte(3) shr 6)
            return AdtsFrame(headerSize, if (channels == 0) null else configOf((byte(2) shr 6) + 1, byte(2) shr 2 and 0xF, channels))
        }

        /** The config of the AAC that [stream] describes, as its headers will say it, or null when the stream does not say enough. */
        fun configOf(stream: StreamInfo): ByteArray? {
            val audio = stream.audio ?: return null
            // The headers speak of the core of HE-AAC, which has half of the samples, and in the second version one channel.
            val isHigh = stream.codecProfile == HE || stream.codecProfile == HE_V2
            val rate = RATES.indexOf(if (isHigh) audio.sampleRate / 2 else audio.sampleRate)
            val channels = if (stream.codecProfile == HE_V2) 1 else if (audio.channels == 8) 7 else audio.channels
            if (rate < 0 || channels !in 1..7) return null
            val type = stream.codecProfile?.takeIf { it in 0..3 }?.plus(1) ?: LOW_COMPLEXITY
            return configOf(type, rate, channels)
        }

        private fun configOf(type: Int, rate: Int, channels: Int): ByteArray =
            byteArrayOf((type shl 3 or (rate shr 1)).toByte(), (rate and 1 shl 7 or (channels shl 3)).toByte())

        private const val LOW_COMPLEXITY = 2
        private const val HE = 4
        private const val HE_V2 = 28
        /** The sample rates in the order of their numbers. */
        val RATES = listOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350)
    }
}

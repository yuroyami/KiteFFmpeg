package io.github.yuroyami.kiteffmpeg.dsl

import io.github.yuroyami.kiteffmpeg.FFmpegError
import io.github.yuroyami.kiteffmpeg.FFmpegException

/**
 * A key of an MP4 under Common Encryption (ISO/IEC 23001-7), for [DemuxOptions.decryptionKeys] and
 * [MuxOptions.encryption]. Its [toString] shows the [id] and never the key, and so does every message of the library.
 *
 * This is for keys that your app has. Nothing here talks to a licence server.
 *
 * @param key the 16 bytes of the AES key.
 * @param id the 16 bytes by which the file names the key, or null for the key of every track that no other key names.
 *           Encrypting needs one.
 * @throws FFmpegException with [FFmpegError.InvalidArgument] when either has another length.
 */
public class EncryptionKey @Throws(FFmpegException::class) public constructor(key: ByteArray, id: ByteArray? = null) {
    /** The key in hexadecimal digits, which is how FFmpeg takes it. */
    internal val keyDigits: String = digitsOf(key, "An encryption key")

    /** The [id] in hexadecimal digits. */
    internal val idDigits: String? = id?.let { digitsOf(it, "The id of an encryption key") }

    override fun equals(other: Any?): Boolean =
        other is EncryptionKey && keyDigits == other.keyDigits && idDigits == other.idDigits

    override fun hashCode(): Int = 31 * keyDigits.hashCode() + idDigits.hashCode()

    override fun toString(): String = "EncryptionKey(id=$idDigits)"

    private companion object {
        const val LENGTH = 16

        fun digitsOf(bytes: ByteArray, what: String): String {
            if (bytes.size != LENGTH) throw invalid("$what has $LENGTH bytes, and this one has ${bytes.size}")
            return bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        }
    }
}

internal fun invalid(message: String): FFmpegException = FFmpegException(FFmpegError.InvalidArgument(0, message))

/**
 * The options that open an input with these keys. An MP4 takes the first ones, and an HLS stream hands the ones of
 * [SEGMENT_OPTIONS] to its segments, before the [segmentOptions] that the caller has for them.
 */
internal fun List<EncryptionKey>.decryptionOptions(segmentOptions: String?): List<Pair<String, String>> {
    if (isEmpty()) return emptyList()
    if (count { it.idDigits == null } > 1) throw invalid("Only one decryption key can do without an id")
    val own = firstOrNull { it.idDigits == null }?.keyDigits
    val named = filter { it.idDigits != null }.joinToString(":") { "${it.idDigits}=${it.keyDigits}" }
    return buildList {
        own?.let { add(DECRYPTION_KEY to it) }
        if (named.isNotEmpty()) add(DECRYPTION_KEYS to named)
        val segments = listOfNotNull(own?.let { "$DECRYPTION_KEY=$it" }, "$DECRYPTION_KEYS='$named'".takeIf { named.isNotEmpty() }, segmentOptions?.takeIf { it.isNotEmpty() })
        add(SEGMENT_OPTIONS to segments.joinToString(":"))
    }
}

/**
 * The names of [unused] without what [decryptionOptions] gave twice: one input reads the keys from either place and
 * leaves the other. They stay when it read neither.
 */
internal fun unusedOptions(options: Map<String, String>, unused: List<String>): List<String> {
    val given = options[SEGMENT_OPTIONS]?.startsWith("decryption_key") == true
    if (!given) return unused
    val own = unused - SEGMENT_OPTIONS
    return if (SEGMENT_OPTIONS in unused) own else own - setOf(DECRYPTION_KEY, DECRYPTION_KEYS)
}

private const val DECRYPTION_KEY = "decryption_key"
private const val DECRYPTION_KEYS = "decryption_keys"
internal const val SEGMENT_OPTIONS: String = "seg_format_options"

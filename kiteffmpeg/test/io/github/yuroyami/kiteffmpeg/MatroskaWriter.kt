package io.github.yuroyami.kiteffmpeg

/** A minimal EBML writer: each element is its ID, its size in the fewest bytes, and its payload. */
internal class Ebml {
    private val out = mutableListOf<Byte>()

    fun bytes(): ByteArray = out.toByteArray()

    fun raw(vararg values: Int) {
        values.forEach { out += it.toByte() }
    }

    fun element(id: Int, payload: ByteArray) {
        var idLength = 1
        while (idLength < 4 && id ushr (8 * idLength) != 0) idLength++
        for (i in idLength - 1 downTo 0) out += (id ushr (8 * i)).toByte()
        var sizeLength = 1
        while (payload.size.toLong() >= (1L shl (7 * sizeLength)) - 1) sizeLength++
        val size = payload.size.toLong() or (1L shl (7 * sizeLength))
        for (i in sizeLength - 1 downTo 0) out += (size ushr (8 * i)).toByte()
        payload.forEach { out += it }
    }

    fun uint(id: Int, value: Long) {
        var length = 1
        while (length < 8 && value ushr (8 * length) != 0L) length++
        element(id, ByteArray(length) { (value ushr (8 * (length - 1 - it))).toByte() })
    }

    fun string(id: Int, value: String) = element(id, value.encodeToByteArray())

    fun master(id: Int, body: Ebml.() -> Unit) = element(id, Ebml().apply(body).bytes())
}

/** A Matroska file of one video track at 25 pictures a second. Every packet is a keyframe block at its place. */
internal fun matroskaVideo(
    docType: String,
    codecId: String,
    width: Int,
    height: Int,
    packets: List<ByteArray>,
    codecPrivate: ByteArray? = null,
): ByteArray = Ebml().apply {
    master(0x1A45DFA3) { string(0x4282, docType) }
    master(0x18538067) {
        master(0x1549A966) { uint(0x2AD7B1, 1_000_000) }
        master(0x1654AE6B) {
            master(0xAE) {
                uint(0xD7, 1)
                uint(0x73C5, 1)
                uint(0x83, 1)
                string(0x86, codecId)
                uint(0x23E383, 40_000_000)
                codecPrivate?.let { element(0x63A2, it) }
                master(0xE0) {
                    uint(0xB0, width.toLong())
                    uint(0xBA, height.toLong())
                }
            }
        }
        master(0x1F43B675) {
            uint(0xE7, 0)
            packets.forEachIndexed { index, packet ->
                val at = index * 40
                element(0xA3, byteArrayOf(0x81.toByte(), (at shr 8).toByte(), at.toByte(), 0x80.toByte()) + packet)
            }
        }
    }
}.bytes()

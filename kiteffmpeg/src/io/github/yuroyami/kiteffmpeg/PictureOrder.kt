package io.github.yuroyami.kiteffmpeg

/**
 * The place of each packet's picture on the screen, for a stream that states no times and whose
 * pictures decode in another order than they show, as H.264 and H.265 with B-frames (#362).
 *
 * The codec states the place of a picture as a number that grows in the order the pictures show, with
 * gaps, and starts again at some keyframes. All pictures before such a keyframe show before all after
 * it, so inside one count a picture's place is the number of pictures with a lower number. A packet
 * is held until no later picture can still go before it: H.264 and H.265 let at most 16 pictures
 * decode ahead of one that shows before them.
 *
 * FFmpeg's own bitstream filter for this, `dts2pts`, gives two pictures the same time around a
 * keyframe that starts the count again, so this does not use it.
 *
 * Not thread safe. [P] is the packet, [emit] gets each one in decode order and owns it from then on,
 * with its place in decode order and on the screen. The decode place is moved back so far that no
 * picture decodes after it shows; [delay] is what the stream says about that distance.
 */
internal class PictureOrder<P : Any>(
    private val delay: Int,
    private val emit: (packet: P, decoded: Long, shown: Long) -> Unit,
) {
    /** The pictures of one count: their numbers in order, less the lowest [settled], which are places already given out for good. */
    private class Count(val firstPlace: Long) {
        val numbers = ArrayList<Int>()
        var settled = 0
        val size: Int get() = settled + numbers.size
        val highest: Int get() = numbers.last()

        fun add(number: Int) {
            val at = numbers.binarySearch(number)
            numbers.add(if (at < 0) -at - 1 else at + 1, number)
            // Old numbers are kept for some hundred pictures only, so a stream with one keyframe costs no more.
            if (numbers.size > 2 * KEPT) {
                numbers.subList(0, KEPT).clear()
                settled += KEPT
            }
        }

        fun placeOf(number: Int): Long = firstPlace + settled + numbers.binarySearch(number).let { if (it < 0) -it - 1 else it }
        fun after(number: Int): Int = numbers.size - (numbers.binarySearch(number).let { if (it < 0) -it - 1 else it + 1 })
    }

    private class Held<P>(val packet: P, val count: Count, val number: Int)

    private val held = ArrayDeque<Held<P>>()
    private var count = Count(0L)
    private var given = 0L
    private var ahead = -1L

    /** Takes the next packet in decode order. [number] is the codec's own, or null when it states none, and then the picture shows last so far. */
    fun add(packet: P, number: Int?, isKeyframe: Boolean) {
        if (count.size > 0 && isKeyframe && number != null && number <= count.highest) count = Count(count.firstPlace + count.size)
        val own = number ?: if (count.size == 0) 0 else count.highest + 1
        count.add(own)
        held.addLast(Held(packet, count, own))
        while (held.isNotEmpty() && held.first().let { it.count !== count || it.count.after(it.number) > MOST_AHEAD }) give()
    }

    /** Gives out what is held, after the last packet. */
    fun finish() {
        while (held.isNotEmpty()) give()
    }

    /** Hands what is held to [free] and forgets it. */
    fun discard(free: (P) -> Unit) {
        while (held.isNotEmpty()) free(held.removeFirst().packet)
    }

    private fun give() {
        if (ahead < 0L) {
            ahead = held.withIndex().maxOf { (at, item) -> given + at - item.count.placeOf(item.number) }.coerceAtLeast(delay.toLong())
        }
        val item = held.removeFirst()
        emit(item.packet, given++ - ahead, item.count.placeOf(item.number))
    }

    private companion object {
        const val MOST_AHEAD = 16
        const val KEPT = 128
    }
}

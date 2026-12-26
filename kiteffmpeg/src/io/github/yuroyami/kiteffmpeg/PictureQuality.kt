package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.cancellation.CancellationException

/**
 * How much picture quality an encode lost. [measure] compares it with the original (#547).
 *
 * SSIM says how alike the shapes of two pictures are, and 1.0 is the same picture. PSNR says in decibels how far their
 * pixels lie apart, and more is better. Both cover the brightness and the colour together, as the value `All` of FFmpeg's
 * `ssim` filter and the value `average` of its `psnr` filter do. They rank encodes of one film. Two films with the same
 * value do not look equally good.
 *
 * @property averageSsim the mean of the SSIM of all pictures, up to 1.0
 * @property lowestSsim the SSIM of the worst picture
 * @property averagePsnr the PSNR of the mean error of all pictures, in decibels. It is [Double.POSITIVE_INFINITY] when
 *   every picture is the same as in the original
 * @property lowestPsnr the PSNR of the worst picture, in decibels
 * @property pictures the values of each picture of the encode, in the order that they show
 * @property originalSize the size of the pictures of the original, which is the size that was compared
 * @property encodedSize the size of the pictures of the encode, before they were scaled to [originalSize]
 */
public class PictureQuality internal constructor(
    public val averageSsim: Double,
    public val lowestSsim: Double,
    public val averagePsnr: Double,
    public val lowestPsnr: Double,
    public val pictures: List<PictureScore>,
    public val originalSize: VideoSize,
    public val encodedSize: VideoSize,
) {
    /**
     * Whether the pictures of the encode had another size than the original and were scaled to it before the comparison.
     * The values then count what the smaller picture lost too.
     */
    public val isScaled: Boolean get() = originalSize != encodedSize

    override fun equals(other: Any?): Boolean = this === other || other is PictureQuality &&
        averageSsim.equals(other.averageSsim) && lowestSsim.equals(other.lowestSsim) && averagePsnr.equals(other.averagePsnr) &&
        lowestPsnr.equals(other.lowestPsnr) && pictures == other.pictures && originalSize == other.originalSize && encodedSize == other.encodedSize

    override fun hashCode(): Int {
        var result = averageSsim.hashCode()
        result = 31 * result + lowestSsim.hashCode()
        result = 31 * result + averagePsnr.hashCode()
        result = 31 * result + lowestPsnr.hashCode()
        result = 31 * result + pictures.hashCode()
        result = 31 * result + originalSize.hashCode()
        return 31 * result + encodedSize.hashCode()
    }

    override fun toString(): String = "PictureQuality(averageSsim=$averageSsim, lowestSsim=$lowestSsim, averagePsnr=$averagePsnr, " +
        "lowestPsnr=$lowestPsnr, pictures=${pictures.size}, originalSize=$originalSize, encodedSize=$encodedSize)"

    /** Measures encodes. */
    public companion object {
        /**
         * Compares each picture of [encoded] with the picture of [original] at the same time.
         *
         * ```kotlin
         * val quality = PictureQuality.measure(MediaInput.path("film.mov"), MediaInput.path("film.mp4"))
         * println("SSIM ${quality.averageSsim}, worst ${quality.lowestSsim}, PSNR ${quality.averagePsnr} dB")
         * ```
         *
         * - Times count from the first picture of each file, and the nearest picture of the original counts. So an encode with
         *   another frame rate can be compared too, but one that was cut out of the middle cannot: cut the original first.
         * - Pictures of another size are scaled to the size of the original, and [isScaled] says so. When one file turns its
         *   pictures upright with a note and the other one does not, both are turned upright.
         * - Pictures of another pixel format, range or matrix are converted to those of the original. A file that does not state its range or its matrix is taken to
         *   have those of the other one.
         * - It decodes both files from the start to the end, on the CPU.
         *
         * @param dispatcher where the work runs. Null runs it on `Dispatchers.IO`
         * @throws FFmpegException when a file cannot be read, with [FFmpegError.StreamNotFound] when one has no video, with
         *   [FFmpegError.InvalidData] when one has no picture that decodes, and with [FFmpegError.FilterNotFound] in a build
         *   without the filters `ssim` and `psnr`, such as the web modules
         */
        @Throws(FFmpegException::class, CancellationException::class)
        public suspend fun measure(original: MediaInput, encoded: MediaInput, dispatcher: CoroutineDispatcher? = null): PictureQuality =
            TODO("declared, and not built yet")
    }
}

/**
 * What [PictureQuality.measure] found for one picture of the encode.
 *
 * @property positionMicros when the picture shows, counted from the start of the encoded file, as
 *   [MediaSource.extractFrame] takes it
 * @property ssim how alike the two pictures are, up to 1.0 for the same picture
 * @property psnr how far the two pictures lie apart, in decibels. The same picture gives [Double.POSITIVE_INFINITY]
 */
public class PictureScore internal constructor(public val positionMicros: Long, public val ssim: Double, public val psnr: Double) {
    override fun equals(other: Any?): Boolean = this === other || other is PictureScore &&
        positionMicros == other.positionMicros && ssim.equals(other.ssim) && psnr.equals(other.psnr)

    override fun hashCode(): Int = 31 * (31 * positionMicros.hashCode() + ssim.hashCode()) + psnr.hashCode()

    override fun toString(): String = "PictureScore(positionMicros=$positionMicros, ssim=$ssim, psnr=$psnr)"
}

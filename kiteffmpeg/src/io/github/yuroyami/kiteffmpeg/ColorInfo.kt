package io.github.yuroyami.kiteffmpeg

/**
 * The colour metadata a renderer must honour to draw a frame correctly.
 *
 * None of this is subtle once it is wrong, and all of it is already known at decode time:
 *
 * | Field | What a wrong value looks like |
 * |---|---|
 * | [matrix] | Hues shift. Faces go green or magenta, worst on saturated reds. |
 * | [fullRange] | Blacks turn grey and whites clip, or contrast is crushed. |
 * | [chromaLocation] | Colour bleeds half a pixel at sharp coloured edges. |
 * | [transfer] | High dynamic range content looks washed out or far too dark. |
 *
 * What a stream or a frame declares is kept, and what it does not declare is guessed: many containers
 * declare nothing, and [guessFor] gives the conventional interpretation. [matrixSpecified],
 * [primariesSpecified], [transferSpecified] and [rangeSpecified] tell the two apart. A declared number
 * that these types have no name for is not replaced by a guess: its field is `Unspecified` and its flag
 * is true, so a renderer can say that it does not know the colour.
 */
public class ColorInfo(
    public val matrix: ColorMatrix = ColorMatrix.Unspecified,
    public val primaries: ColorPrimaries = ColorPrimaries.Unspecified,
    public val transfer: ColorTransfer = ColorTransfer.Unspecified,
    /** True for 0 to 255. False for the 16 to 235 studio range, or when no range was declared. */
    public val fullRange: Boolean = false,
    public val chromaLocation: ChromaLocation = ChromaLocation.Unspecified,
    /** Distinguishes an explicitly declared studio range from an absent range declaration. */
    public val rangeSpecified: Boolean = false,
    /**
     * True when the container or codec DECLARED this matrix, false when [guessFor] supplied it.
     *
     * A guessed value is a good default and a bad fact. Tone mapping, a colour-managed compositor
     * and a remux that copies tags all want to know which they are holding: copying a guess into an
     * output declares something the source never said. Range has carried this distinction from the
     * start; these three did not, so every consumer saw BT.709 and could not tell whether the file
     * said so or whether it was 1080 lines tall.
     */
    public val matrixSpecified: Boolean = false,
    /** True when the primaries were declared rather than guessed. See [matrixSpecified]. */
    public val primariesSpecified: Boolean = false,
    /** True when the transfer function was declared rather than guessed. See [matrixSpecified]. */
    public val transferSpecified: Boolean = false,
    /**
     * How the alpha plane relates to the colours. [AlphaMode.Unspecified] for a picture without alpha,
     * and for a file that does not say it, which nearly always means straight alpha.
     */
    public val alphaMode: AlphaMode = AlphaMode.Unspecified,
) {
    /** The constructor before [alphaMode] existed, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(
        matrix: ColorMatrix = ColorMatrix.Unspecified,
        primaries: ColorPrimaries = ColorPrimaries.Unspecified,
        transfer: ColorTransfer = ColorTransfer.Unspecified,
        fullRange: Boolean = false,
        chromaLocation: ChromaLocation = ChromaLocation.Unspecified,
        rangeSpecified: Boolean = false,
        matrixSpecified: Boolean = false,
        primariesSpecified: Boolean = false,
        transferSpecified: Boolean = false,
    ) : this(
        matrix, primaries, transfer, fullRange, chromaLocation, rangeSpecified, matrixSpecified, primariesSpecified,
        transferSpecified, AlphaMode.Unspecified,
    )

    /** True when the transfer function means high dynamic range. */
    public val isHdr: Boolean
        get() = transfer == ColorTransfer.SmpteSt2084 || transfer == ColorTransfer.AribStdB67

    /**
     * This colour with every guessed field reset to unspecified, so that only what the source
     * declared is left. Pass it to [VideoEncoderSpec.color] to write a source's colour into an
     * output without writing a guess as if it were a fact.
     */
    public fun withoutGuesses(): ColorInfo = ColorInfo(
        matrix = if (matrixSpecified) matrix else ColorMatrix.Unspecified,
        primaries = if (primariesSpecified) primaries else ColorPrimaries.Unspecified,
        transfer = if (transferSpecified) transfer else ColorTransfer.Unspecified,
        fullRange = rangeSpecified && fullRange,
        chromaLocation = chromaLocation,
        rangeSpecified = rangeSpecified,
        matrixSpecified = matrixSpecified,
        primariesSpecified = primariesSpecified,
        transferSpecified = transferSpecified,
        alphaMode = alphaMode,
    )

    /** True when nothing usable was declared, so [guessFor] should be applied. */
    public val isUnspecified: Boolean
        get() = matrix == ColorMatrix.Unspecified &&
            primaries == ColorPrimaries.Unspecified &&
            transfer == ColorTransfer.Unspecified &&
            chromaLocation == ChromaLocation.Unspecified &&
            !rangeSpecified

    public companion object {
        public val Unspecified: ColorInfo = ColorInfo()

        /**
         * The conventional reading when a container declares nothing, which is common.
         *
         * Standard definition is BT.601 and high definition is BT.709, and every player applies
         * that rule because using one default for both visibly wrongs half the world's video. A
         * picture is high definition when it is at least 1280 wide or more than 576 lines tall,
         * as mpv and libplacebo decide, so a 1280x536 film in a scope ratio is BT.709 (#194). Two
         * refinements below that:
         *
         * - the two standard definition families do not share primaries. 525-line content (NTSC,
         *   480 lines and below) is SMPTE 170M; 625-line content (PAL and SECAM, up to 576 lines)
         *   is BT.470BG. Both use the same BT.601 matrix coefficients, which is why the matrix is
         *   the same for the pair and only the primaries move.
         * - a height that is zero or negative describes nothing, so it is answered with
         *   [Unspecified] rather than being swept into the high definition branch. A guess made
         *   from a size that does not exist is not a guess, it is noise. A [width] of zero or less
         *   is unknown, and the height decides alone.
         *
         * This stays a heuristic over the picture size. A caller that knows the frame rate, the
         * container or the origin of the media can do better, and should: nothing here overrides a
         * real declaration, it only fills a silence. The library's own readers read the declared
         * transfer first: a PQ or HLG stream is not filled in from its size.
         */
        public fun guessFor(width: Int, height: Int): ColorInfo = when {
            height <= 0 -> Unspecified
            width >= 1280 || height > 576 -> ColorInfo(ColorMatrix.Bt709, ColorPrimaries.Bt709, ColorTransfer.Bt709)
            height <= 480 -> ColorInfo(
                ColorMatrix.Smpte170m,
                ColorPrimaries.Smpte170m,
                ColorTransfer.Bt709,
            )
            else -> ColorInfo(
                ColorMatrix.Bt470bg,
                ColorPrimaries.Bt470bg,
                ColorTransfer.Bt709,
            )
        }

        /**
         * [guessFor] with the width unknown, so the height decides alone. A picture whose width
         * is known should pass it: a 1280x536 film is high definition, which its height alone
         * does not say.
         */
        public fun guessFor(height: Int): ColorInfo = guessFor(0, height)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ColorInfo) return false
        return matrix == other.matrix &&
            primaries == other.primaries &&
            transfer == other.transfer &&
            fullRange == other.fullRange &&
            chromaLocation == other.chromaLocation &&
            rangeSpecified == other.rangeSpecified &&
            matrixSpecified == other.matrixSpecified &&
            primariesSpecified == other.primariesSpecified &&
            transferSpecified == other.transferSpecified &&
            alphaMode == other.alphaMode
    }

    override fun hashCode(): Int {
        var result = matrix.hashCode()
        result = 31 * result + primaries.hashCode()
        result = 31 * result + transfer.hashCode()
        result = 31 * result + fullRange.hashCode()
        result = 31 * result + chromaLocation.hashCode()
        result = 31 * result + rangeSpecified.hashCode()
        result = 31 * result + matrixSpecified.hashCode()
        result = 31 * result + primariesSpecified.hashCode()
        result = 31 * result + transferSpecified.hashCode()
        result = 31 * result + alphaMode.hashCode()
        return result
    }

    override fun toString(): String =
        "ColorInfo(matrix=$matrix, primaries=$primaries, transfer=$transfer, fullRange=$fullRange, chromaLocation=$chromaLocation, rangeSpecified=$rangeSpecified, matrixSpecified=$matrixSpecified, primariesSpecified=$primariesSpecified, transferSpecified=$transferSpecified, alphaMode=$alphaMode)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        matrix: ColorMatrix = this.matrix,
        primaries: ColorPrimaries = this.primaries,
        transfer: ColorTransfer = this.transfer,
        fullRange: Boolean = this.fullRange,
        chromaLocation: ChromaLocation = this.chromaLocation,
        rangeSpecified: Boolean = this.rangeSpecified,
        matrixSpecified: Boolean = this.matrixSpecified,
        primariesSpecified: Boolean = this.primariesSpecified,
        transferSpecified: Boolean = this.transferSpecified,
        alphaMode: AlphaMode = this.alphaMode,
    ): ColorInfo = ColorInfo(matrix, primaries, transfer, fullRange, chromaLocation, rangeSpecified, matrixSpecified, primariesSpecified, transferSpecified, alphaMode)

    /** The copy before [alphaMode] existed, kept for binary compatibility. It keeps [alphaMode]. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        matrix: ColorMatrix = this.matrix,
        primaries: ColorPrimaries = this.primaries,
        transfer: ColorTransfer = this.transfer,
        fullRange: Boolean = this.fullRange,
        chromaLocation: ChromaLocation = this.chromaLocation,
        rangeSpecified: Boolean = this.rangeSpecified,
        matrixSpecified: Boolean = this.matrixSpecified,
        primariesSpecified: Boolean = this.primariesSpecified,
        transferSpecified: Boolean = this.transferSpecified,
    ): ColorInfo = ColorInfo(matrix, primaries, transfer, fullRange, chromaLocation, rangeSpecified, matrixSpecified, primariesSpecified, transferSpecified, alphaMode)
}

/** How the alpha plane of a picture relates to its colours. Values match FFmpeg's `AVAlphaMode`. */
public enum class AlphaMode(public val avValue: Int) {
    /** The file says nothing, or the picture has no alpha. */
    Unspecified(0),
    /** The colours are already multiplied by the alpha. */
    Premultiplied(1),
    /** The colours are independent of the alpha. PNG is always straight. */
    Straight(2),
    ;

    public companion object {
        public fun fromAv(value: Int): AlphaMode = entries.firstOrNull { it.avValue == value } ?: Unspecified
    }
}

/** The YCbCr to RGB matrix. Values match FFmpeg's `AVColorSpace`. */
public enum class ColorMatrix(public val avValue: Int) {
    Rgb(0),
    Bt709(1),
    Unspecified(2),
    Fcc(4),
    /** BT.601 625 line, and what standard definition PAL content uses. */
    Bt470bg(5),
    /** BT.601 525 line, and what standard definition NTSC content uses. */
    Smpte170m(6),
    Smpte240m(7),
    YCgCo(8),
    /** BT.2020 non-constant luminance, which is what real BT.2020 content uses. */
    Bt2020Ncl(9),
    Bt2020Cl(10),
    /** SMPTE ST 2085, Y'D'zD'x. */
    Smpte2085(11),
    /** Non-constant luminance with coefficients that the primaries give. */
    ChromaDerivedNcl(12),
    /** Constant luminance with coefficients that the primaries give. */
    ChromaDerivedCl(13),
    ICtCp(14),
    /** SMPTE ST 2128, the IPT-C2 of Dolby Vision profile 5. */
    IptC2(15),
    /** The lossless YCgCo-R with two extra bits of depth, for screen content. */
    YCgCoRe(16),
    /** The lossless YCgCo-R with one extra bit of depth, for screen content. */
    YCgCoRo(17),
    ;

    public companion object {
        public fun fromAv(value: Int): ColorMatrix = entries.firstOrNull { it.avValue == value } ?: Unspecified
    }
}

/** The colour primaries. Values match FFmpeg's `AVColorPrimaries`. */
public enum class ColorPrimaries(public val avValue: Int) {
    Bt709(1),
    Unspecified(2),
    Bt470m(4),
    Bt470bg(5),
    Smpte170m(6),
    Smpte240m(7),
    Film(8),
    Bt2020(9),
    SmpteSt428(10),
    SmpteSt431(11),
    SmpteSt432(12),
    /** EBU Tech. 3213-E, which is also JEDEC P22 phosphors. */
    Ebu3213(22),
    /** Panasonic V-Gamut. FFmpeg's own number, which no file format carries. */
    VGamut(256),
    ;

    public companion object {
        public fun fromAv(value: Int): ColorPrimaries = entries.firstOrNull { it.avValue == value } ?: Unspecified
    }
}

/** The transfer function, meaning the gamma curve. Values match FFmpeg's `AVColorTransferCharacteristic`. */
public enum class ColorTransfer(public val avValue: Int) {
    Bt709(1),
    Unspecified(2),
    Gamma22(4),
    Gamma28(5),
    Smpte170m(6),
    Smpte240m(7),
    Linear(8),
    Log(9),
    LogSqrt(10),
    Iec6196624(11),
    Bt1361Ecg(12),
    Iec6196621(13),
    Bt2020Ten(14),
    Bt2020Twelve(15),
    /** Perceptual quantiser, which is HDR10 and Dolby Vision. */
    SmpteSt2084(16),
    SmpteSt428(17),
    /** Hybrid log gamma, which is broadcast HDR. */
    AribStdB67(18),
    /** Panasonic V-Log. FFmpeg's own number, which no file format carries. */
    VLog(256),
    ;

    public companion object {
        public fun fromAv(value: Int): ColorTransfer = entries.firstOrNull { it.avValue == value } ?: Unspecified
    }
}

/** Where a chroma sample sits relative to its luma samples. Values match FFmpeg's `AVChromaLocation`. */
public enum class ChromaLocation(public val avValue: Int) {
    Unspecified(0),
    /** MPEG-2 and H.264 default. */
    Left(1),
    /** JPEG and MPEG-1 default. */
    Center(2),
    TopLeft(3),
    Top(4),
    BottomLeft(5),
    Bottom(6),
    ;

    public companion object {
        public fun fromAv(value: Int): ChromaLocation = entries.firstOrNull { it.avValue == value } ?: Unspecified
    }
}

/**
 * What a container says a stream is for. Every flag that FFmpeg knows is here.
 *
 * A track menu needs this. Without [forced] a player cannot mark or auto-select forced subtitles,
 * which is the difference between showing a translation of one foreign line and showing every
 * subtitle in the film. Without [attachedPicture] album art is treated as a one frame video stream
 * and the player tries to synchronise to it. Without [descriptions] and [comment] an audio
 * description for blind viewers or a director's commentary looks like an ordinary audio track,
 * and can be picked for someone who did not ask for it. Without [cleanEffects] a film can play
 * without its dialogue.
 */
public class Disposition(
    public val default: Boolean = false,
    public val forced: Boolean = false,
    public val hearingImpaired: Boolean = false,
    public val visualImpaired: Boolean = false,
    /**
     * Pictures stored beside the programme, not video, and never the synchronisation master. Cover
     * art holds exactly one picture. A stream that is also [timedThumbnails] holds one for each
     * place it marks.
     */
    public val attachedPicture: Boolean = false,
    /**
     * The stream describes what is on screen, for viewers who cannot see it: audio description,
     * or subtitles that describe sounds. MPEG-TS and some Matroska files mark the same audio as
     * [visualImpaired] instead, so a caller looking for descriptive audio checks both.
     */
    public val descriptions: Boolean = false,
    /** A commentary track, such as a director's commentary, not the programme's own sound. */
    public val comment: Boolean = false,
    /** The stream is in the original language of the programme. Matroska and MP4 write it. */
    public val original: Boolean = false,
    /** The stream is a dub, in another language than the original. At most one of this and [original] is true. */
    public val dub: Boolean = false,
    /**
     * Sound that carries the music and the effects and no voices, which a broadcast or a film ships for
     * dubbing. Played alone it has no dialogue.
     */
    public val cleanEffects: Boolean = false,
    /** Karaoke sound, such as a song without its lead voice. */
    public val karaoke: Boolean = false,
    /** The lyrics of a song. */
    public val lyrics: Boolean = false,
    /**
     * A part that another stream needs beside it, such as the MPEG-TS sound that is mixed into a main
     * programme, or one tile of a HEIF picture. Alone it is incomplete.
     */
    public val dependent: Boolean = false,
    /** Subtitles that write down the speech and the sounds, usually for viewers who cannot hear them. */
    public val captions: Boolean = false,
    /** A subtitle stream of data tied to times, which is not for showing. Leave it out of a menu. */
    public val metadata: Boolean = false,
    /**
     * Small pictures at times of the programme, such as the chapter pictures of a MOV file. Such a
     * stream is also [attachedPicture], and holds more than one picture.
     */
    public val timedThumbnails: Boolean = false,
    /** A video stream of still pictures. */
    public val stillImage: Boolean = false,
    /**
     * Sound to mix with a spatial track and keep in place when the head of the listener turns, such as
     * a narration.
     */
    public val nonDiegetic: Boolean = false,
    /** A video stream of several layers, such as the two views of a stereoscopic picture. */
    public val multilayer: Boolean = false,
) {
    /** The constructor before [original] and the flags after it, kept for compiled callers. */
    @Deprecated("Use the constructor with every flag.", level = DeprecationLevel.HIDDEN)
    public constructor(
        default: Boolean = false,
        forced: Boolean = false,
        hearingImpaired: Boolean = false,
        visualImpaired: Boolean = false,
        attachedPicture: Boolean = false,
        descriptions: Boolean = false,
        comment: Boolean = false,
    ) : this(default, forced, hearingImpaired, visualImpaired, attachedPicture, descriptions, comment, original = false)

    public companion object {
        public val None: Disposition = Disposition()
    }

    private val flags: List<Boolean>
        get() = listOf(
            default, forced, hearingImpaired, visualImpaired, attachedPicture, descriptions, comment,
            original, dub, cleanEffects, karaoke, lyrics, dependent, captions, metadata, timedThumbnails,
            stillImage, nonDiegetic, multilayer,
        )

    /** The C layer's `KC_DISPOSITION_*` bits, which [dispositionOf] reads: one for each of [flags], in their order. */
    internal val bits: Int
        get() = flags.foldIndexed(0) { index, bits, set -> if (set) bits or (1 shl index) else bits }

    override fun equals(other: Any?): Boolean =
        this === other || (other is Disposition && flags == other.flags)

    override fun hashCode(): Int = flags.hashCode()

    override fun toString(): String =
        "Disposition(" +
            "default=$default, forced=$forced, hearingImpaired=$hearingImpaired, visualImpaired=$visualImpaired, " +
            "attachedPicture=$attachedPicture, descriptions=$descriptions, comment=$comment, original=$original, " +
            "dub=$dub, cleanEffects=$cleanEffects, karaoke=$karaoke, lyrics=$lyrics, " +
            "dependent=$dependent, captions=$captions, metadata=$metadata, timedThumbnails=$timedThumbnails, " +
            "stillImage=$stillImage, nonDiegetic=$nonDiegetic, multilayer=$multilayer)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        default: Boolean = this.default,
        forced: Boolean = this.forced,
        hearingImpaired: Boolean = this.hearingImpaired,
        visualImpaired: Boolean = this.visualImpaired,
        attachedPicture: Boolean = this.attachedPicture,
        descriptions: Boolean = this.descriptions,
        comment: Boolean = this.comment,
        original: Boolean = this.original,
        dub: Boolean = this.dub,
        cleanEffects: Boolean = this.cleanEffects,
        karaoke: Boolean = this.karaoke,
        lyrics: Boolean = this.lyrics,
        dependent: Boolean = this.dependent,
        captions: Boolean = this.captions,
        metadata: Boolean = this.metadata,
        timedThumbnails: Boolean = this.timedThumbnails,
        stillImage: Boolean = this.stillImage,
        nonDiegetic: Boolean = this.nonDiegetic,
        multilayer: Boolean = this.multilayer,
    ): Disposition = Disposition(
        default, forced, hearingImpaired, visualImpaired, attachedPicture, descriptions, comment, original,
        dub, cleanEffects, karaoke, lyrics, dependent, captions, metadata, timedThumbnails, stillImage,
        nonDiegetic, multilayer,
    )

    /** The copy before [original] and the flags after it, kept for compiled callers. */
    @Deprecated("Use the copy with every flag.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        default: Boolean = this.default,
        forced: Boolean = this.forced,
        hearingImpaired: Boolean = this.hearingImpaired,
        visualImpaired: Boolean = this.visualImpaired,
        attachedPicture: Boolean = this.attachedPicture,
        descriptions: Boolean = this.descriptions,
        comment: Boolean = this.comment,
    ): Disposition = copy(
        default, forced, hearingImpaired, visualImpaired, attachedPicture, descriptions, comment,
        original = original,
    )
}

/**
 * Applies [ColorInfo.guessFor] to whatever [declared] left Unspecified, recording which fields were
 * the container's word and which were this library's.
 *
 * Every backend used to do this inline with its own `copy()`, which is how the web ended up not
 * doing it at all and the two frame readers ended up differing from the two parameter readers.
 *
 * A stream that declares a PQ or HLG transfer and leaves its primaries or matrix out is guessed as
 * BT.2020 with the non-constant luminance matrix, whatever its height (#230). Every HDR10, HLG and
 * Dolby Vision base layer delivery format names exactly that pair, and libplacebo infers the same
 * primaries from an HDR transfer. Guessed from the height, a 2160p HLG capture read as BT.709, and
 * a tone mapper that trusts the primaries skipped the gamut step and drew it undersaturated. mpv
 * still guesses an HDR stream's matrix from its size; this does not, because no delivery format
 * pairs an HDR transfer with another matrix.
 */
internal fun resolveDeclaredColor(declared: ColorInfo, width: Int, height: Int): ColorInfo {
    val guessed = if (declared.isHdr) {
        ColorInfo(ColorMatrix.Bt2020Ncl, ColorPrimaries.Bt2020, declared.transfer)
    } else {
        ColorInfo.guessFor(width, height)
    }
    // The flag of a caller counts too: a declared number without a name here arrives as Unspecified.
    val matrixSpecified = declared.matrixSpecified || declared.matrix != ColorMatrix.Unspecified
    val primariesSpecified = declared.primariesSpecified || declared.primaries != ColorPrimaries.Unspecified
    val transferSpecified = declared.transferSpecified || declared.transfer != ColorTransfer.Unspecified
    return declared.copy(
        matrix = if (matrixSpecified) declared.matrix else guessed.matrix,
        primaries = if (primariesSpecified) declared.primaries else guessed.primaries,
        transfer = if (transferSpecified) declared.transfer else guessed.transfer,
        matrixSpecified = matrixSpecified,
        primariesSpecified = primariesSpecified,
        transferSpecified = transferSpecified,
    )
}

/**
 * The colour of a stream or a frame from FFmpeg's own numbers, which every backend reads. It decides on
 * the numbers whether a field was declared, so one that has no name here is not taken for a silence
 * (#415). 2 is H.273's "unspecified" in all three fields. 0 is reserved for primaries and transfer,
 * and files write it for "unknown"; as a matrix it is RGB.
 */
internal fun declaredColor(
    matrix: Int,
    primaries: Int,
    transfer: Int,
    range: Int,
    chromaLocation: Int,
    alphaMode: Int,
    width: Int,
    height: Int,
): ColorInfo = resolveDeclaredColor(
    ColorInfo(
        matrix = ColorMatrix.fromAv(matrix),
        primaries = ColorPrimaries.fromAv(primaries),
        transfer = ColorTransfer.fromAv(transfer),
        // AVCOL_RANGE_JPEG is 2. Anything else means the studio range, which almost all video uses.
        fullRange = range == 2,
        chromaLocation = ChromaLocation.fromAv(chromaLocation),
        rangeSpecified = range == 1 || range == 2,
        matrixSpecified = matrix != AV_UNSPECIFIED,
        primariesSpecified = primaries != AV_UNSPECIFIED && primaries != 0,
        transferSpecified = transfer != AV_UNSPECIFIED && transfer != 0,
        alphaMode = AlphaMode.fromAv(alphaMode),
    ),
    width,
    height,
)

/** AVCOL_SPC_UNSPECIFIED, AVCOL_PRI_UNSPECIFIED and AVCOL_TRC_UNSPECIFIED. */
private const val AV_UNSPECIFIED = 2

/** The [Disposition] of the C layer's `KC_DISPOSITION_*` bits, one spelling for every backend (#460). */
internal fun dispositionOf(bits: Int): Disposition {
    fun has(bit: Int) = bits and (1 shl bit) != 0
    return Disposition(
        default = has(0),
        forced = has(1),
        hearingImpaired = has(2),
        visualImpaired = has(3),
        attachedPicture = has(4),
        descriptions = has(5),
        comment = has(6),
        original = has(7),
        dub = has(8),
        cleanEffects = has(9),
        karaoke = has(10),
        lyrics = has(11),
        dependent = has(12),
        captions = has(13),
        metadata = has(14),
        timedThumbnails = has(15),
        stillImage = has(16),
        nonDiegetic = has(17),
        multilayer = has(18),
    )
}

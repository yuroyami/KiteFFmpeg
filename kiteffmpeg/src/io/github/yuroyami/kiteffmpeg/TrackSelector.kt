package io.github.yuroyami.kiteffmpeg

/**
 * The policy that picks which video, audio and subtitle stream to play when the caller did not name one.
 *
 * [MediaSource.primaryVideo] and [MediaSource.primaryAudio] apply [Default]. A player with its own
 * preferences builds a selector and calls [selectVideo], [selectAudio] or [selectSubtitle] with
 * [MediaSource.streams].
 *
 * The rules, in order:
 *
 * - Video: the first stream that is not cover art ([Disposition.attachedPicture]) and not a part of
 *   another picture ([Disposition.dependent]), such as a tile or the gain map of a photo. A file whose
 *   only video is one of these gets that picture, because a picture beats nothing.
 * - Audio: a stream for a special audience never beats an ordinary sibling. Special means audio
 *   description ([Disposition.descriptions] or [Disposition.visualImpaired]), commentary
 *   ([Disposition.comment]) or a hearing-impaired mix ([Disposition.hearingImpaired]). So does a
 *   track that is not the whole sound: music and effects without speech ([Disposition.cleanEffects]),
 *   karaoke ([Disposition.karaoke]) and a part of another stream ([Disposition.dependent]). Among the
 *   streams left, the best-ranked [preferredAudioLanguages] match wins, then among the streams of
 *   that language the closest one, then the stream the container marks [Disposition.default],
 *   then container order.
 * - Audio beside a picture: in a source with programmes, such as a transport stream carrying
 *   several channels, the audio rules choose only among the sound of the picture's own programme,
 *   so the picture fixes the channel and a language preference never moves the sound to another
 *   one. Pass the picture and [MediaSource.programs] to the [selectAudio] that takes them.
 * - Subtitles: [selectSubtitle] can answer that none should show, and its KDoc has the rules.
 */
public class TrackSelector(
    /**
     * Audio languages, best first, as BCP 47 tags or ISO 639 codes. A preference matches a stream
     * whose `language` names the same language, however either spells it: `en`, `eng` and `en-GB`
     * are all English, and `de`, `deu` and `ger` all German. Among the streams that match one
     * preference, one whose script and then region agree with it comes first, then one that names
     * none, then one that names another: `pt-BR` takes a `pt-BR` stream over a plain `por` one and
     * that over `pt-PT`, which it still takes over nothing. A region implies the script of Chinese,
     * so `zh-TW` is `zh-Hant`. The two written forms of Norwegian, `nb` and `nn`, both match `no` and
     * each other: the same form comes first, then plain `no`, then the other form. Filipino (`fil`) and
     * Tagalog (`tl`) count as one language. A related language is not the language (`enm`, Middle English, is
     * not `en`), and a code that names none (`und`, `mul`, `mis`, `zxx`, `qaa` to `qtz`) matches
     * nothing. A tag not led by a language code, such as `x-klingon`, matches its own spelling
     * without regard to case. Empty lets the other rules decide.
     */
    public val preferredAudioLanguages: List<String> = emptyList(),
    /**
     * Subtitle languages, best first, written and matched as [preferredAudioLanguages] is. Empty for a
     * viewer who asked for no subtitles.
     */
    public val preferredSubtitleLanguages: List<String> = emptyList(),
) {
    /** The constructor before [preferredSubtitleLanguages], kept for compiled callers. */
    @Deprecated("Use the constructor with preferredSubtitleLanguages.", level = DeprecationLevel.HIDDEN)
    public constructor(preferredAudioLanguages: List<String> = emptyList()) : this(preferredAudioLanguages, emptyList())

    /** The video stream to play from [streams], or null when there is none. */
    public fun selectVideo(streams: List<StreamInfo>): StreamInfo? =
        streams.firstOrNull { it.type == MediaType.Video && !it.disposition.attachedPicture && !it.disposition.dependent }
            ?: streams.firstOrNull { it.type == MediaType.Video && !it.disposition.attachedPicture }
            ?: streams.firstOrNull { it.type == MediaType.Video }

    /**
     * The audio stream to play beside [video], or null when there is none (#165).
     *
     * [programs] are the source's [MediaSource.programs]. When [video] sits in a programme, the
     * candidates are the audio streams of [streams] that share one of its programmes or, when
     * those programmes hold no audio, the ones that sit in no programme. Audio that only other
     * programmes hold is never a candidate, so a multiplex never plays one channel's picture with
     * another channel's sound. With no programmes, a null [video] or a video in no programme,
     * every audio stream is a candidate, as in the [selectAudio] that takes the streams alone. The
     * audio rules of [TrackSelector] then pick among the candidates.
     */
    public fun selectAudio(streams: List<StreamInfo>, programs: List<Program>, video: StreamInfo?): StreamInfo? {
        return pickAudio(beside(streams.filter { it.type == MediaType.Audio }, programs, video))
    }

    /**
     * The subtitle stream to show beside [video] and [audio], or null when none should show.
     *
     * - The best-ranked [preferredSubtitleLanguages] match wins. Among the streams of that language, one with
     *   the whole dialogue comes before one for a special audience, such as [Disposition.hearingImpaired],
     *   [Disposition.captions] or a commentary, and that before one with only the foreign parts
     *   ([Disposition.forced]). Then the closest match wins, then the stream marked [Disposition.default].
     * - Without a match, it is the stream that the container marks [Disposition.default].
     * - Without that, it is a [Disposition.forced] stream in the language of [audio], which
     *   translates only the foreign parts.
     *
     * A stream of data ([Disposition.metadata]) is never picked. With [programs] and a [video] that
     * sits in one of them, only the streams of its programmes count, as in [selectAudio].
     */
    public fun selectSubtitle(
        streams: List<StreamInfo>,
        programs: List<Program> = emptyList(),
        video: StreamInfo? = null,
        audio: StreamInfo? = null,
    ): StreamInfo? {
        val shown = streams.filter { it.type == MediaType.Subtitle && !it.disposition.metadata && !it.disposition.dependent }
        val candidates = beside(shown, programs, video)
        val wanted = preferredSubtitleLanguages.map { it to LanguageTag.parse(it) }
        val matches = candidates.associateWith { match(wanted, it.language) }
        val wish = candidates.filter { matches[it] != null }.minWithOrNull(
            compareBy<StreamInfo>(
                { matches.getValue(it)!!.preference },
                { if (it.disposition.forced) 2 else if (it.disposition.isSubtitleForSpecialAudience) 1 else 0 },
                { -matches.getValue(it)!!.closeness },
                { if (it.disposition.default) 0 else 1 },
            ),
        )
        return wish
            ?: candidates.firstOrNull { it.disposition.default }
            ?: candidates.firstOrNull { it.disposition.forced && audio != null && sameLanguage(it.language, audio.language) }
    }

    /**
     * Those of [candidates] that belong to the picture [video] (#165): the ones in its programmes or, when
     * those hold none, the ones in no programme. All of them without a programme of the picture.
     */
    private fun beside(candidates: List<StreamInfo>, programs: List<Program>, video: StreamInfo?): List<StreamInfo> {
        val homes = if (video == null) emptyList() else programs.filter { video.index in it.streamIndices }
        if (homes.isEmpty()) return candidates
        val near = homes.flatMapTo(HashSet()) { it.streamIndices }
        val placed = programs.flatMapTo(HashSet()) { it.streamIndices }
        return candidates.filter { it.index in near }.ifEmpty { candidates.filter { it.index !in placed } }
    }

    /** Whether two streams name one language, or neither names any. */
    private fun sameLanguage(one: String?, other: String?): Boolean =
        LanguageTag.parse(one)?.language == LanguageTag.parse(other)?.language

    /**
     * The audio stream to play from [streams], or null when there is none. It knows nothing of
     * programmes, so for a source that has them use the [selectAudio] that takes the picture and
     * the programmes.
     */
    public fun selectAudio(streams: List<StreamInfo>): StreamInfo? =
        pickAudio(streams.filter { it.type == MediaType.Audio })

    /** The audio rules applied to [audio], which holds only audio streams, in container order. */
    private fun pickAudio(audio: List<StreamInfo>): StreamInfo? {
        val candidates = audio.filter { !it.disposition.isForSpecialAudience }.ifEmpty { audio }
        val wanted = preferredAudioLanguages.map { it to LanguageTag.parse(it) }
        val matches = candidates.associateWith { match(wanted, it.language) }
        // minWithOrNull keeps the first of equal streams, so container order breaks every tie.
        return candidates.minWithOrNull(
            compareBy<StreamInfo>(
                { matches.getValue(it)?.preference ?: wanted.size },
                { -(matches.getValue(it)?.closeness ?: 0) },
                { if (it.disposition.default) 0 else 1 },
            ),
        )
    }

    /** The first of [wanted] that a stream tagged [language] matches, and how closely, or null. */
    private fun match(wanted: List<Pair<String, LanguageTag?>>, language: String?): Match? {
        val tag = LanguageTag.parse(language)
        wanted.forEachIndexed { index, (raw, want) ->
            val closeness = when {
                want != null && tag != null -> if (want.language == tag.language) closeness(want, tag) else null
                // Neither names a language. Two tags that are no language codes at all can still be
                // spelled alike, but `und` never matches `und`.
                want == null && tag == null && !LanguageTag.isLanguageCode(raw) &&
                    !LanguageTag.isLanguageCode(language) && raw.trim().equals(language?.trim(), ignoreCase = true) -> 0
                else -> null
            }
            if (closeness != null) return Match(index, closeness)
        }
        return null
    }

    /**
     * How well [tag] agrees with [want], a tag of the same language: a script outweighs a region,
     * and a subtag that disagrees counts against a stream where one it lacks does not.
     */
    private fun closeness(want: LanguageTag, tag: LanguageTag): Int {
        fun agreement(wanted: String?, got: String?): Int = when {
            wanted == null || got == null -> 0
            wanted == got -> 1
            else -> -1
        }
        return 16 * agreement(want.variant, tag.variant) +
            4 * agreement(want.impliedScript, tag.impliedScript) + agreement(want.region, tag.region)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TrackSelector) return false
        return preferredAudioLanguages == other.preferredAudioLanguages &&
            preferredSubtitleLanguages == other.preferredSubtitleLanguages
    }

    override fun hashCode(): Int {
        var result = preferredAudioLanguages.hashCode()
        result = 31 * result + preferredSubtitleLanguages.hashCode()
        return result
    }

    override fun toString(): String = "TrackSelector(preferredAudioLanguages=$preferredAudioLanguages, preferredSubtitleLanguages=$preferredSubtitleLanguages)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        preferredAudioLanguages: List<String> = this.preferredAudioLanguages,
        preferredSubtitleLanguages: List<String> = this.preferredSubtitleLanguages,
    ): TrackSelector = TrackSelector(preferredAudioLanguages, preferredSubtitleLanguages)

    /** The copy before [preferredSubtitleLanguages], kept for compiled callers. */
    @Deprecated("Use the copy with preferredSubtitleLanguages.", level = DeprecationLevel.HIDDEN)
    public fun copy(preferredAudioLanguages: List<String> = this.preferredAudioLanguages): TrackSelector =
        TrackSelector(preferredAudioLanguages, preferredSubtitleLanguages)

    private class Match(val preference: Int, val closeness: Int)

    public companion object {
        /** The selector with no language preference. */
        public val Default: TrackSelector = TrackSelector()
    }
}

/** Sound for a special audience, sound without the speech, or a part of a sound: never picked over ordinary audio. */
private val Disposition.isForSpecialAudience: Boolean
    get() = descriptions || visualImpaired || comment || hearingImpaired || cleanEffects || karaoke || dependent

/** Subtitles that hold more or something else than the dialogue: sounds, a commentary, a description or lyrics. */
private val Disposition.isSubtitleForSpecialAudience: Boolean
    get() = hearingImpaired || visualImpaired || captions || descriptions || comment || lyrics || karaoke

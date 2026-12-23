package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The stream [TrackSelector] picks from a stream list, one rule per test. */
class TrackSelectorTest {

    private fun stream(
        index: Int,
        type: MediaType,
        language: String? = null,
        disposition: Disposition = Disposition.None,
    ) = StreamInfo(
        index = index,
        type = type,
        codec = CodecId(if (type == MediaType.Video) "h264" else "aac"),
        timeBase = Rational(1, 1000),
        durationMicros = null,
        bitrateBps = null,
        metadata = listOfNotNull(language?.let { "language" to it }).toMap(),
        disposition = disposition,
    )

    @Test
    fun coverArtNeverBeatsARealVideoStream() {
        val cover = stream(0, MediaType.Video, disposition = Disposition(attachedPicture = true))
        val video = stream(1, MediaType.Video)
        assertEquals(video, TrackSelector.Default.selectVideo(listOf(cover, video)))
    }

    @Test
    fun aFileWhoseOnlyVideoIsItsCoverArtGetsThePicture() {
        val cover = stream(0, MediaType.Video, disposition = Disposition(attachedPicture = true))
        assertEquals(cover, TrackSelector.Default.selectVideo(listOf(stream(1, MediaType.Audio), cover)))
    }

    @Test
    fun aPartOfAnotherPictureNeverBeatsAWholeOne() {
        val tile = stream(0, MediaType.Video, disposition = Disposition(dependent = true))
        val picture = stream(1, MediaType.Video)
        assertEquals(picture, TrackSelector.Default.selectVideo(listOf(tile, picture)))
        assertEquals(tile, TrackSelector.Default.selectVideo(listOf(tile, stream(1, MediaType.Audio))))
    }

    @Test
    fun theFirstAudioStreamWinsWhenNothingElseDecides() {
        val first = stream(1, MediaType.Audio)
        val second = stream(2, MediaType.Audio)
        assertEquals(first, TrackSelector.Default.selectAudio(listOf(stream(0, MediaType.Video), first, second)))
    }

    @Test
    fun audioDescriptionNeverBeatsAnOrdinarySibling() {
        val described = stream(1, MediaType.Audio, disposition = Disposition(descriptions = true))
        val alsoDescribed = stream(2, MediaType.Audio, disposition = Disposition(visualImpaired = true))
        val ordinary = stream(3, MediaType.Audio)
        assertEquals(ordinary, TrackSelector.Default.selectAudio(listOf(described, alsoDescribed, ordinary)))
    }

    @Test
    fun commentaryAndAHearingImpairedMixNeverBeatAnOrdinarySibling() {
        val commentary = stream(1, MediaType.Audio, disposition = Disposition(comment = true))
        val clearDialogue = stream(2, MediaType.Audio, disposition = Disposition(hearingImpaired = true))
        val ordinary = stream(3, MediaType.Audio)
        assertEquals(ordinary, TrackSelector.Default.selectAudio(listOf(commentary, clearDialogue, ordinary)))
    }

    @Test
    fun soundWithoutSpeechAndSoundThatIsOnlyAPartNeverBeatAnOrdinarySibling() {
        val ordinary = stream(9, MediaType.Audio)
        val special = listOf(Disposition(cleanEffects = true), Disposition(karaoke = true), Disposition(dependent = true))
        for (disposition in special) {
            val first = stream(1, MediaType.Audio, disposition = disposition)
            assertEquals(ordinary, TrackSelector.Default.selectAudio(listOf(first, ordinary)), "$disposition")
            assertEquals(first, TrackSelector.Default.selectAudio(listOf(first)), "$disposition")
        }
    }

    @Test
    fun aSpecialStreamIsStillPickedWhenItIsTheOnlyAudio() {
        val commentary = stream(1, MediaType.Audio, disposition = Disposition(comment = true))
        assertEquals(commentary, TrackSelector.Default.selectAudio(listOf(stream(0, MediaType.Video), commentary)))
    }

    @Test
    fun aPreferredLanguageBeatsContainerOrder() {
        val english = stream(1, MediaType.Audio, language = "eng")
        val japanese = stream(2, MediaType.Audio, language = "jpn")
        assertEquals(japanese, TrackSelector(listOf("jpn")).selectAudio(listOf(english, japanese)))
    }

    @Test
    fun preferredLanguagesAreRankedBestFirst() {
        val english = stream(1, MediaType.Audio, language = "eng")
        val japanese = stream(2, MediaType.Audio, language = "jpn")
        val french = stream(3, MediaType.Audio, language = "fre")
        assertEquals(french, TrackSelector(listOf("fre", "jpn")).selectAudio(listOf(english, japanese, french)))
    }

    @Test
    fun aLanguageMatchesOnItsPrimarySubtagAndWithoutRegardToCase() {
        val british = stream(1, MediaType.Audio, language = "en-GB")
        val japanese = stream(2, MediaType.Audio, language = "JPN")
        assertEquals(british, TrackSelector(listOf("EN")).selectAudio(listOf(japanese, british)))
        assertEquals(japanese, TrackSelector(listOf("jpn")).selectAudio(listOf(british, japanese)))
    }

    @Test
    fun aTwoLetterAndAThreeLetterCodeNameOneLanguage() {
        val english = stream(1, MediaType.Audio, language = "eng")
        val japanese = stream(2, MediaType.Audio, language = "jpn")
        assertEquals(japanese, TrackSelector(listOf("ja")).selectAudio(listOf(english, japanese)))
        val tagged = stream(3, MediaType.Audio, language = "en")
        assertEquals(tagged, TrackSelector(listOf("eng")).selectAudio(listOf(japanese, tagged)))
    }

    @Test
    fun bothThreeLetterCodesOfALanguageNameIt() {
        val french = stream(1, MediaType.Audio, language = "fra")
        val german = stream(2, MediaType.Audio, language = "deu")
        assertEquals(german, TrackSelector(listOf("ger")).selectAudio(listOf(french, german)))
        val chinese = stream(3, MediaType.Audio, language = "chi")
        assertEquals(chinese, TrackSelector(listOf("zh")).selectAudio(listOf(french, chinese)))
        assertEquals(chinese, TrackSelector(listOf("zho")).selectAudio(listOf(french, chinese)))
    }

    @Test
    fun theRegionAPreferenceNamesWinsAmongStreamsOfItsLanguage() {
        val european = stream(1, MediaType.Audio, language = "pt-PT", disposition = Disposition(default = true))
        val brazilian = stream(2, MediaType.Audio, language = "pt-BR")
        assertEquals(brazilian, TrackSelector(listOf("pt-BR")).selectAudio(listOf(european, brazilian)))
        assertEquals(european, TrackSelector(listOf("pt-BR")).selectAudio(listOf(european)))
    }

    @Test
    fun aStreamThatSaysNoRegionBeatsOneThatNamesAnother() {
        val european = stream(1, MediaType.Audio, language = "pt-PT", disposition = Disposition(default = true))
        val portuguese = stream(2, MediaType.Audio, language = "por")
        assertEquals(portuguese, TrackSelector(listOf("pt-BR")).selectAudio(listOf(european, portuguese)))
    }

    @Test
    fun aScriptBeatsARegionAndARegionCanImplyAScript() {
        val simplified = stream(1, MediaType.Audio, language = "zh-Hans-TW")
        val traditional = stream(2, MediaType.Audio, language = "zh-HK")
        assertEquals(traditional, TrackSelector(listOf("zh-Hant-TW")).selectAudio(listOf(simplified, traditional)))
        val mainland = stream(3, MediaType.Audio, language = "zh-CN")
        val taiwanese = stream(4, MediaType.Audio, language = "zh-TW")
        assertEquals(taiwanese, TrackSelector(listOf("zh-Hant")).selectAudio(listOf(mainland, taiwanese)))
    }

    @Test
    fun theOrderOfThePreferencesComesBeforeHowCloseAStreamIs() {
        val european = stream(1, MediaType.Audio, language = "pt-PT")
        val english = stream(2, MediaType.Audio, language = "en")
        assertEquals(european, TrackSelector(listOf("pt-BR", "en")).selectAudio(listOf(english, european)))
    }

    @Test
    fun theTwoWrittenFormsOfNorwegianMeetPlainNorwegian() {
        val english = stream(1, MediaType.Audio, language = "eng", disposition = Disposition(default = true))
        for ((wanted, tagged) in listOf("nb-NO" to "nor", "nn-NO" to "nor", "nb-NO" to "no", "no" to "nob", "no" to "nno", "nob" to "nn")) {
            val norwegian = stream(2, MediaType.Audio, language = tagged)
            assertEquals(norwegian, TrackSelector(listOf(wanted)).selectAudio(listOf(english, norwegian)), "$wanted against $tagged")
        }
    }

    @Test
    fun theSameWrittenFormOfNorwegianComesFirstAndTheOtherLast() {
        val nynorsk = stream(1, MediaType.Audio, language = "nn-NO", disposition = Disposition(default = true))
        val plain = stream(2, MediaType.Audio, language = "nor")
        val bokmal = stream(3, MediaType.Audio, language = "nob")
        val selector = TrackSelector(listOf("nb-NO"))
        assertEquals(bokmal, selector.selectAudio(listOf(nynorsk, plain, bokmal)))
        assertEquals(plain, selector.selectAudio(listOf(nynorsk, plain)))
        assertEquals(nynorsk, TrackSelector(listOf("nn")).selectAudio(listOf(bokmal, plain, nynorsk)))
        assertEquals(plain, TrackSelector(listOf("no")).selectAudio(listOf(plain, bokmal)))
    }

    @Test
    fun theCodeAPhoneReportsMeetsTheOneAFileCarries() {
        val english = stream(1, MediaType.Audio, language = "eng", disposition = Disposition(default = true))
        for ((wanted, tagged) in listOf("fil-PH" to "tgl", "fil-PH" to "tl", "tl" to "fil", "sq-AL" to "als", "ku-TR" to "kmr")) {
            val track = stream(2, MediaType.Audio, language = tagged)
            assertEquals(track, TrackSelector(listOf(wanted)).selectAudio(listOf(english, track)), "$wanted against $tagged")
        }
    }

    @Test
    fun aRelatedLanguageIsNotTheLanguage() {
        val middleEnglish = stream(1, MediaType.Audio, language = "enm")
        val japanese = stream(2, MediaType.Audio, language = "jpn", disposition = Disposition(default = true))
        assertEquals(japanese, TrackSelector(listOf("en")).selectAudio(listOf(middleEnglish, japanese)))
    }

    @Test
    fun aCodeThatNamesNoLanguageMatchesNothing() {
        val undetermined = stream(1, MediaType.Audio, language = "und")
        val japanese = stream(2, MediaType.Audio, language = "jpn", disposition = Disposition(default = true))
        assertEquals(japanese, TrackSelector(listOf("und")).selectAudio(listOf(undetermined, japanese)))
        assertEquals(japanese, TrackSelector(listOf("qaa")).selectAudio(listOf(stream(3, MediaType.Audio, language = "qaa"), japanese)))
    }

    @Test
    fun aTagThatIsNoCodeMatchesItsOwnSpelling() {
        val klingon = stream(1, MediaType.Audio, language = "x-klingon")
        val japanese = stream(2, MediaType.Audio, language = "jpn", disposition = Disposition(default = true))
        assertEquals(klingon, TrackSelector(listOf("X-Klingon")).selectAudio(listOf(japanese, klingon)))
    }

    @Test
    fun theDefaultFlagBeatsContainerOrder() {
        val first = stream(1, MediaType.Audio)
        val marked = stream(2, MediaType.Audio, disposition = Disposition(default = true))
        assertEquals(marked, TrackSelector.Default.selectAudio(listOf(first, marked)))
    }

    @Test
    fun aPreferredLanguageBeatsTheDefaultFlag() {
        val english = stream(1, MediaType.Audio, language = "eng", disposition = Disposition(default = true))
        val japanese = stream(2, MediaType.Audio, language = "jpn")
        assertEquals(japanese, TrackSelector(listOf("jpn")).selectAudio(listOf(english, japanese)))
    }

    @Test
    fun aPreferredLanguageNeverPromotesAudioForASpecialAudience() {
        val describedJapanese = stream(1, MediaType.Audio, language = "jpn", disposition = Disposition(visualImpaired = true))
        val english = stream(2, MediaType.Audio, language = "eng")
        assertEquals(english, TrackSelector(listOf("jpn")).selectAudio(listOf(describedJapanese, english)))
    }

    private fun program(id: Int, vararg streams: Int) = Program(id = id, number = id, streamIndices = streams.toList())

    @Test
    fun aPreferredLanguageNeverTakesTheSoundOfAnotherProgramme() {
        val video = stream(0, MediaType.Video)
        val french = stream(1, MediaType.Audio, language = "fra")
        val otherPicture = stream(2, MediaType.Video)
        val english = stream(3, MediaType.Audio, language = "eng")
        val streams = listOf(video, french, otherPicture, english)
        val programs = listOf(program(1, 0, 1), program(2, 2, 3))
        assertEquals(french, TrackSelector(listOf("eng")).selectAudio(streams, programs, video))
        assertEquals(english, TrackSelector(listOf("fra")).selectAudio(streams, programs, otherPicture))
    }

    @Test
    fun aPictureInTwoProgrammesTakesTheSoundOfEither() {
        val video = stream(0, MediaType.Video)
        val french = stream(1, MediaType.Audio, language = "fra")
        val english = stream(2, MediaType.Audio, language = "eng")
        val german = stream(3, MediaType.Audio, language = "deu")
        val streams = listOf(video, french, english, german)
        val programs = listOf(program(1, 0, 1), program(2, 0, 2), program(3, 3))
        assertEquals(english, TrackSelector(listOf("eng")).selectAudio(streams, programs, video))
        assertEquals(french, TrackSelector(listOf("deu")).selectAudio(streams, programs, video))
    }

    @Test
    fun soundInNoProgrammeCountsOnlyWhenThePicturesProgrammesHaveNone() {
        val video = stream(0, MediaType.Video)
        val own = stream(1, MediaType.Audio, language = "fra")
        val other = stream(2, MediaType.Audio, language = "eng")
        val loose = stream(3, MediaType.Audio, language = "eng")
        val english = TrackSelector(listOf("eng"))
        assertEquals(own, english.selectAudio(listOf(video, own, other, loose), listOf(program(1, 0, 1), program(2, 2)), video))
        assertEquals(loose, english.selectAudio(listOf(video, other, loose), listOf(program(1, 0), program(2, 2)), video))
        assertNull(english.selectAudio(listOf(video, other), listOf(program(1, 0), program(2, 2)), video))
    }

    @Test
    fun withoutAProgrammeForThePictureEverySoundIsACandidate() {
        val video = stream(0, MediaType.Video)
        val first = stream(1, MediaType.Audio, language = "fra")
        val english = stream(2, MediaType.Audio, language = "eng")
        val streams = listOf(video, first, english)
        val selector = TrackSelector(listOf("eng"))
        assertEquals(english, selector.selectAudio(streams, emptyList(), video))
        assertEquals(english, selector.selectAudio(streams, listOf(program(1, 1)), video))
        assertEquals(english, selector.selectAudio(streams, listOf(program(1, 0, 1)), null))
    }

    @Test
    fun noStreamOfTheKindAnswersNull() {
        assertNull(TrackSelector.Default.selectVideo(listOf(stream(0, MediaType.Audio))))
        assertNull(TrackSelector.Default.selectAudio(listOf(stream(0, MediaType.Video))))
    }

    private fun subtitle(index: Int, language: String?, disposition: Disposition = Disposition.None) =
        stream(index, MediaType.Subtitle, language = language, disposition = disposition)

    @Test
    fun aSubtitleShowsWhenTheViewerOrTheFileAsksForOne() {
        val english = subtitle(1, "eng")
        val french = subtitle(2, "fra")
        assertNull(TrackSelector.Default.selectSubtitle(listOf(english, french)))
        assertEquals(french, TrackSelector(preferredSubtitleLanguages = listOf("fr", "en")).selectSubtitle(listOf(english, french)))
        assertNull(TrackSelector(preferredSubtitleLanguages = listOf("de")).selectSubtitle(listOf(english, french)))
        val marked = subtitle(3, "fra", Disposition(default = true))
        assertEquals(marked, TrackSelector(preferredSubtitleLanguages = listOf("de")).selectSubtitle(listOf(english, marked)))
    }

    @Test
    fun theWholeDialogueComesBeforeASpecialTrackOfTheLanguage() {
        val forced = subtitle(1, "eng", Disposition(forced = true, default = true))
        val deaf = subtitle(2, "eng", Disposition(hearingImpaired = true))
        val whole = subtitle(3, "eng")
        val french = subtitle(4, "fra")
        val selector = TrackSelector(preferredSubtitleLanguages = listOf("en", "fr"))
        assertEquals(whole, selector.selectSubtitle(listOf(forced, deaf, whole, french)))
        assertEquals(deaf, selector.selectSubtitle(listOf(forced, deaf, french)))
        assertEquals(forced, selector.selectSubtitle(listOf(forced, french)))
    }

    @Test
    fun aForcedSubtitleShowsOnlyBesideTheSoundOfItsLanguage() {
        val forced = subtitle(1, "eng", Disposition(forced = true))
        val streams = listOf(forced, subtitle(2, "eng"))
        assertEquals(forced, TrackSelector.Default.selectSubtitle(streams, audio = stream(5, MediaType.Audio, language = "en")))
        assertNull(TrackSelector.Default.selectSubtitle(streams, audio = stream(5, MediaType.Audio, language = "jpn")))
        assertNull(TrackSelector.Default.selectSubtitle(streams))
    }

    @Test
    fun aSubtitleOfAnotherProgrammeOrOfDataIsNeverPicked() {
        val video = stream(0, MediaType.Video)
        val own = subtitle(1, "fra")
        val other = subtitle(2, "eng")
        val data = subtitle(3, "eng", Disposition(metadata = true))
        val selector = TrackSelector(preferredSubtitleLanguages = listOf("en", "fr"))
        val programs = listOf(program(1, 0, 1, 3), program(2, 2))
        assertEquals(own, selector.selectSubtitle(listOf(video, own, other, data), programs, video))
    }
}

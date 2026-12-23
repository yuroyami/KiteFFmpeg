package io.github.yuroyami.kiteffmpeg

/**
 * Two pictures of 32 by 32 in MP4, HEVC with 10 bits and PQ from x265 (#512). A script wrote an HDR10+ SEI message
 * before each one. The expected values are what `ffprobe -show_frames` of FFmpeg 6.1 prints for the file.
 */
internal object Hdr10PlusContractMedia {
    /** The file. */
    val bytes: ByteArray by lazy {
        decodeBase64(
            "AAAAHGZ0eXBpc29tAAACAGlzb21pc28ybXA0MQAAAAhmcmVlAAABDm1kYXQAAAAYQAEMAf//AiAAAAMAkAAAAwAAAwAekoCQAAAAK0IBAQIgAAADAJAA" +
            "AAMAAAMAHqBCCE2WSrkyvAWoSIBIIAAAAwAgAAADAyEAAAAGRAHBc9CJAAAARU4BBEC1ADwAAQQBQAAMgEo4IfwMsgF3JAgB4CgOEFCUcMgAeZAD6lgS" +
            "wtBLAvhfUxiOMABGaZmkyFeeCWK8xbXOY8oAgAAAAAsoAa8dgO4kc/CYAAAAAEdOAQRAtQA8AAEEAYACAAEABcAEwAIAAgAAAwEAAgACAAAH0YagV+QA" +
            "AEnjRgQA8BQHCChKOAAAAwDAAEAAEAAIAAP/4AAAgAAAAAoCAdAJfhDGO/qEAAADY21vb3YAAABsbXZoZAAAAAAAAAAAAAAAAAAAA+gAAABQAAEAAAEA" +
            "AAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAIAAAKydHJhawAAAFx0" +
            "a2hkAAAAAwAAAAAAAAAAAAAAAQAAAAAAAABQAAAAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAQAAAAAAgAAAAIAAA" +
            "AAAAJGVkdHMAAAAcZWxzdAAAAAAAAAABAAAAUAAAAAAAAQAAAAACKm1kaWEAAAAgbWRoZAAAAAAAAAAAAAAAAAAST4AAAXcAVcQAAAAAAC1oZGxyAAAA" +
            "AAAAAAB2aWRlAAAAAAAAAAAAAAAAVmlkZW9IYW5kbGVyAAAAAdVtaW5mAAAAFHZtaGQAAAABAAAAAAAAAAAAAAAkZGluZgAAABxkcmVmAAAAAAAAAAEA" +
            "AAAMdXJsIAAAAAEAAAGVc3RibAAAARVzdHNkAAAAAAAAAAEAAAEFaGV2MQAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAgACAASAAAAEgAAAAAAAAAAQAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABj//wAAAHhodmNDAQIgAAAAkAAAAAAAHvAA/P36+gAADwMgAAEAGEABDAH//wIgAAADAJAAAAMA" +
            "AAMAHpKAkCEAAQArQgEBAiAAAAMAkAAAAwAAAwAeoEIITZZKuTK8BahIgEggAAADACAAAAMDISIAAQAHRAHBc9CJAAAAABNjb2xybmNseAAJABAACQAA" +
            "AAAQcGFzcAAAAAEAAAABAAAAFGJ0cnQAAAAAAABmWAAAZlgAAAAYc3R0cwAAAAAAAAABAAAAAgAAu4AAAAAUc3RzcwAAAAAAAAABAAAAAQAAABxzdHNj" +
            "AAAAAAAAAAEAAAABAAAAAgAAAAEAAAAcc3RzegAAAAAAAAAAAAAAAgAAAK0AAABZAAAAFHN0Y28AAAAAAAAAAQAAACwAAAA9dWR0YQAAADVtZXRhAAAA" +
            "AAAAACFoZGxyAAAAAAAAAABtZGlyYXBwbAAAAAAAAAAAAAAAAAhpbHN0",
        )
    }

    private val lowPercentiles = listOf(Hdr10PlusPercentile(1, 0.0012), Hdr10PlusPercentile(5, 0.009), Hdr10PlusPercentile(10, 0.095))

    /** The first picture has one window with a curve. The second has a window without a curve and one with bounds. */
    val expected: List<Hdr10PlusMetadata> = listOf(
        Hdr10PlusMetadata(
            targetDisplayLuminance = 400.0,
            windows = listOf(
                Hdr10PlusWindow(
                    bounds = null,
                    maxScl = listOf(0.095, 0.087, 0.065),
                    averageMaxRgb = 0.015,
                    percentiles = lowPercentiles + listOf(
                        Hdr10PlusPercentile(25, 0.0003),
                        Hdr10PlusPercentile(50, 0.0025),
                        Hdr10PlusPercentile(75, 0.012),
                        Hdr10PlusPercentile(90, 0.048),
                        Hdr10PlusPercentile(95, 0.061),
                        Hdr10PlusPercentile(99, 0.091),
                    ),
                    toneCurve = Hdr10PlusToneCurve(
                        kneeX = 410 / 4095.0,
                        kneeY = 1638 / 4095.0,
                        anchors = listOf(200, 350, 480, 600, 700, 790, 860, 920, 970).map { it / 1023.0 },
                    ),
                ),
            ),
        ),
        Hdr10PlusMetadata(
            targetDisplayLuminance = 500.0,
            windows = listOf(
                Hdr10PlusWindow(null, listOf(1.0, 0.45, 0.00001), 0.2025, lowPercentiles),
                Hdr10PlusWindow(
                    bounds = Hdr10PlusBounds(left = 8, top = 4, right = 23, bottom = 19),
                    maxScl = listOf(0.00003, 0.00002, 0.00001),
                    averageMaxRgb = 0.00001,
                    percentiles = emptyList(),
                    toneCurve = Hdr10PlusToneCurve(1.0, 0.0, emptyList()),
                ),
            ),
        ),
    )
}

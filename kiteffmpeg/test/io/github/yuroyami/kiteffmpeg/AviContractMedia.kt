package io.github.yuroyami.kiteffmpeg

/**
 * An AVI file, which stores no presentation time, with pictures that show out of order (#335): 24
 * H.264 pictures of 32 by 32 at 25 a second, with a keyframe every 12 and two B-frames between the
 * others. FFmpeg works the time of each picture out while it decodes.
 *
 * ```sh
 * ffmpeg -f lavfi -i testsrc2=size=32x32:rate=25:duration=0.96 -c:v libx264 -bf 2 -g 12 -sc_threshold 0 \
 *     -pix_fmt yuv420p -b_strategy 0 -crf 48 -x264-params threads=1 -bsf:v filter_units=remove_types=6 \
 *     -fflags +bitexact clip.avi
 * ```
 */
internal object AviContractMedia {
    const val SHA256: String = "60de0b65e9f93e47b6012e6697908b05b9aacb68a7ab747bf34c4a4022087bce"

    val bytes: ByteArray by lazy {
        data().also { check(sha256Hex(it) == SHA256) { "AVI contract fixture digest changed" } }
    }

    private fun data(): ByteArray =
        decodeBase64(
            "UklGRtwaAABBVkkgTElTVDgSAABoZHJsYXZpaDgAAABAnAAAAAAAAAAAAAAQCQAAGAAAAAAAAAABAAAAAAAQACAAAAAgAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAExJU1TgEAAAc3RybHN0cmg4AAAAdmlkc0gyNjQAAAAAAAAAAAAAAAABAAAAGQAAAAAAAAAYAAAAhAAAAP////8AAAAAAAAAACAAIABzdHJm" +
            "KAAAACgAAAAgAAAAIAAAAAEAGABIMjY0AAwAAAAAAAAAAAAAAAAAAAAAAABKVU5LGBAAAAQAAAAAAAAAMDBkYw==",
        ) +
        ByteArray(4108) +
        decodeBase64(
            "dnBycEQAAAAAAAAAAAAAABkAAAAgAAAAIAAAAAEAAQAgAAAAIAAAAAEAAAAgAAAAIAAAACAAAAAgAAAAAAAAAAAAAAAAAAAAAAAAAEpVTksEAQAA" +
            "b2RtbGRtbGj4",
        ) +
        ByteArray(251) +
        decodeBase64(
            "SlVOS/gD",
        ) +
        ByteArray(1018) +
        decodeBase64(
            "TElTVAgDAABtb3ZpMDBkY3gAAAAAAAABZ2QACqzZSWwEQAAAAwBAAAAMg8SJZYAAAAABaOvgWSyLAAABZYiEAN9mLQUmPddPW3ZqoRXd8REZGxON" +
            "3rrsJnOMJ8r6AnH0kkIVcbdp/+v1QPHPHhWDLAr60/enLSt4KhPmqj7eNRXSeiw7LeAOcW7K6UUwMGRjDQAAAAAAAAFBmiNsTf/gBGAAMDBkYwwA" +
            "AAAAAAABQZ5BeJv/5IEwMGRjDAAAAAAAAAEBnmJqTf/kgDAwZGMZAAAAAAAAAUGaZkmoQWiZTAm/85NofRk6xVBEwQAwMGRjDQAAAAAAAAFBnoRF" +
            "ESzf5IEAMDBkYwwAAAAAAAABAZ6lak3/5IEwMGRjGgAAAAAAAAFBmqlJqEFsmUwJv/OTaHyLwkoSlomBMDBkYw4AAAAAAAABQZ7HRRUs3/lgQDAw" +
            "ZGMMAAAAAAAAAQGe6GpN/+SAMDBkYxMAAAAAAAABQZrrSahBbJlMFEzf3/fxADAwZGMMAAAAAAAAAQGfCmpN/+SAMDBkY4QAAAAAAAABZ2QACqzZ" +
            "SWwEQAAAAwBAAAAMg8SJZYAAAAABaOvgWSyLAAABZYiCACcOm4oct8+8bYiUvXaPsirwYyJl2zx6daKf/7xfUr4n51oI5djIfTTql1V16pKP/GKU" +
            "9vybD4kE3J/5n+NcLaG70P1Xvb5ipW48fNC7dkSMgjkG749FrfQwMGRjDAAAAAAAAAFBmiNsTf/LgTAwZGMMAAAAAAAAAUGeQXib/+SBMDBkYwwA" +
            "AAAAAAABAZ5iak3/5IEwMGRjEQAAAAAAAAFBmmZJqEFomUwJv8uAADAwZGMNAAAAAAAAAUGehEURLN/kgAAwMGRjDAAAAAAAAAEBnqVqTf/kgTAw" +
            "ZGMRAAAAAAAAAUGaqUmoQWyZTAm/y4AAMDBkYw0AAAAAAAABQZ7HRRUs3+SAADAwZGMMAAAAAAAAAQGe6GpN/+SBMDBkYxIAAAAAAAABQZrrSahB" +
            "bJlMFEzfy4AwMGRjDAAAAAAAAAEBnwpqTf/kgWlkeDGAAQAAMDBkYxAAAAAEAAAAeAAAADAwZGMAAAAAhAAAAA0AAAAwMGRjAAAAAJoAAAAMAAAA" +
            "MDBkYwAAAACuAAAADAAAADAwZGMAAAAAwgAAABkAAAAwMGRjAAAAAOQAAAANAAAAMDBkYwAAAAD6AAAADAAAADAwZGMAAAAADgEAABoAAAAwMGRj" +
            "AAAAADABAAAOAAAAMDBkYwAAAABGAQAADAAAADAwZGMAAAAAWgEAABMAAAAwMGRjAAAAAHYBAAAMAAAAMDBkYxAAAACKAQAAhAAAADAwZGMAAAAA" +
            "FgIAAAwAAAAwMGRjAAAAACoCAAAMAAAAMDBkYwAAAAA+AgAADAAAADAwZGMAAAAAUgIAABEAAAAwMGRjAAAAAGwCAAANAAAAMDBkYwAAAACCAgAA" +
            "DAAAADAwZGMAAAAAlgIAABEAAAAwMGRjAAAAALACAAANAAAAMDBkYwAAAADGAgAADAAAADAwZGMAAAAA2gIAABIAAAAwMGRjAAAAAPQCAAAMAAAA",
        )
}

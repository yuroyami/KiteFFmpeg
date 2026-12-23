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

/**
 * The same in MPEG-4 Part 2: 15 pictures of 32 by 32 at 25 a second, with a second keyframe at the tenth and two
 * B-frames between the others. FFmpeg's parser gives a B-frame its time, and nothing gives one to the other packets.
 *
 * ```sh
 * ffmpeg -f lavfi -i testsrc2=size=32x32:rate=25:duration=0.6 -c:v mpeg4 -bf 2 -g 8 -q:v 20 -threads 1 \
 *     -fflags +bitexact -flags:v +bitexact -bitexact clip.avi
 * ```
 */
internal object Mpeg4AviContractMedia {
    const val SHA256: String = "5cee92f25725b3f5379b526176fc7ece7665029cbdb919df4be4f79824ee0bb9"

    val bytes: ByteArray by lazy {
        data().also { check(sha256Hex(it) == SHA256) { "MPEG-4 AVI contract fixture digest changed" } }
    }

    private fun data(): ByteArray =
        decodeBase64(
            "UklGRvwZAABBVkkgTElTVDgSAABoZHJsYXZpaDgAAABAnAAAqGEAAAAAAAAQCQAADwAAAAAAAAABAAAAAAAQACAAAAAgAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AExJU1TgEAAAc3RybHN0cmg4AAAAdmlkc0ZNUDQAAAAAAAAAAAAAAAABAAAAGQAAAAAAAAAPAAAA3gAAAP////8AAAAAAAAAACAAIABzdHJmKAAAACgA" +
            "AAAgAAAAIAAAAAEAGABGTVA0AAwAAAAAAAAAAAAAAAAAAAAAAABKVU5LGBAAAAQAAAAAAAAAMDBkYw==",
        ) +
        ByteArray(4108) +
        decodeBase64(
            "dnBycEQAAAAAAAAAAAAAABkAAAAgAAAAIAAAAAEAAQAgAAAAIAAAAAEAAAAgAAAAIAAAACAAAAAgAAAAAAAAAAAAAAAAAAAAAAAAAEpVTksEAQAAb2Rt" +
            "bGRtbGj4",
        ) +
        ByteArray(251) +
        decodeBase64(
            "SlVOS/gD",
        ) +
        ByteArray(1018) +
        decodeBase64(
            "TElTVLgCAABtb3ZpMDBkY9oAAAAAAAGw8QAAAbWpEwAAAQAAAAEgCNSNCADNAQQEFBg/AAABswAQBwAAAbYQYo2KiqZLpQhDJxzWk1neIeI/96a4jPr6" +
            "DINRSFsUmlK0F4mpctLerIi1B1Qo6UdEwow0OItV0Ni3eLDEZiYdz4eBqo7Bf2lBQJ2xeVfwXIYvBe4z9phZTBfoTL4DAV0b5Zk7AKqM5vAWCxN/gwiU" +
            "bSSxcRO5zOg46PxrO8DCBx3hSgRBIUpK5oimxnZ0o4uRtlsGwOfT3g2Bz2+kJLAMigyDJzZZ6z29vOcRA7gOezAwZGMIAAAAAAABtlHxQ+8wMGRjCAAA" +
            "AAAAAbaQ4oS/MDBkYwgAAAAAAAG2kWKEvzAwZGMWAAAAAAABtlNhQhb+R47/8R7Wl7ToEgY13zAwZGMLAAAAAAABtpJihJC2jD8AMDBkYwsAAAAAAAG2" +
            "kuKEkL7ptwAwMGRj3gAAAAAAAbDxAAABtakTAAABAAAAASAI1I0IAM0BBAQUGD8AAAGzABAHAAABthTijYs54sD1CshXXWIjOtJqvxDxH/vTXEZ9TQYR" +
            "NRSFsUhwpWgvE13paW9WRFqDqhR0o6JguyXvVNQoabRDAEwMPbY1JEVUdgyge2A462QKv4LkMXgvcZ+0wspgv0Jl8BgK6N8sydgFVGc3gLBYm/wYRKNp" +
            "JYuInc5nQcdDWNZ3gYQOO8KUCIJBdSVzRFNjOzpRxcjbL4Ngc+nvBsDnt55CLMAyKDIMnNlnrPb285xEDuA57zAwZGMKAAAAAAABtpPihJCz/TAwZGMK" +
            "AAAAAAABtpRihJCz/TAwZGMKAAAAAAABtlZxQi8KOzAwZGMIAAAAAAABtpVihN8wMGRjCAAAAAAAAbaV4oTfMDBkYwgAAAAAAAG2V2FD7zAwZGMIAAAA" +
            "AAABtpbihL9pZHgx8AAAADAwZGMQAAAABAAAANoAAAAwMGRjAAAAAOYAAAAIAAAAMDBkYwAAAAD2AAAACAAAADAwZGMAAAAABgEAAAgAAAAwMGRjAAAA" +
            "ABYBAAAWAAAAMDBkYwAAAAA0AQAACwAAADAwZGMAAAAASAEAAAsAAAAwMGRjEAAAAFwBAADeAAAAMDBkYwAAAABCAgAACgAAADAwZGMAAAAAVAIAAAoA" +
            "AAAwMGRjAAAAAGYCAAAKAAAAMDBkYwAAAAB4AgAACAAAADAwZGMAAAAAiAIAAAgAAAAwMGRjAAAAAJgCAAAIAAAAMDBkYwAAAACoAgAACAAAAA==",
        )
}

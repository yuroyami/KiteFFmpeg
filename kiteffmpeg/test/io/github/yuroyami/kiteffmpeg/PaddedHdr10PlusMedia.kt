package io.github.yuroyami.kiteffmpeg

/**
 * One second of HEVC with an HDR10+ message of a fixed length before each picture, as some phones write it (#358).
 * x265 made the pictures from `testsrc2`, 64 by 64 at 25 a second, and the message is the first one of
 * [Hdr10PlusContractMedia] with bytes behind it.
 */
internal object PaddedHdr10PlusMedia {
    /** A Matroska file whose messages have [length] bytes. [last] is the last byte, and the others behind the fields are 0. */
    fun file(length: Int, last: Int = 0): ByteArray {
        val message = message.copyOf(length)
        if (last != 0) message[length - 1] = last.toByte()
        val sei = sei(message)
        return matroskaVideo("matroska", "V_MPEGH/ISO/HEVC", 64, 64, accessUnits().map { (before, picture) -> before + sei + picture })
    }

    /** The parameter sets and the coded picture of each access unit. */
    private fun accessUnits(): List<Pair<ByteArray, ByteArray>> {
        val starts = (0..stream.size - 3).filter { stream[it].toInt() == 0 && stream[it + 1].toInt() == 0 && stream[it + 2].toInt() == 1 }
        val units = starts.mapIndexed { i, start -> stream.copyOfRange(start, starts.getOrElse(i + 1) { stream.size }) }
        var before = ByteArray(0)
        return buildList {
            for (unit in units) {
                if ((unit[3].toInt() shr 1) and 0x3F < 32) {
                    add(before to unit)
                    before = ByteArray(0)
                } else {
                    before += unit
                }
            }
        }
    }

    /** A prefix SEI unit with one registered user data message, type 4. */
    private fun sei(message: ByteArray): ByteArray {
        val size = ByteArray(message.size / 255) { 0xFF.toByte() } + (message.size % 255).toByte()
        val body = byteArrayOf(0x4E, 1, 4) + size + message + 0x80.toByte()
        val out = mutableListOf<Byte>(0, 0, 1)
        var zeros = 0
        for (byte in body) {
            if (zeros == 2 && byte in 0..3) {
                out += 3
                zeros = 0
            }
            out += byte
            zeros = if (byte.toInt() == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    private val message: ByteArray by lazy {
        decodeBase64(
            "tQA8AAEEAUAADIBKOCH8DLIBdyQIAeAoDhBQlHDIAHmQA+pYEsLQSwL4X1MYjjAARmmZpMhXnglivMW1zmPKAA==",
        )
    }

    private val stream: ByteArray by lazy {
        decodeBase64(
            "AAAAAUABDAH//wFgAAADAJAAAAMAAAMAHpKAkAAAAAFCAQEBYAAAAwCQAAADAAADAB6gIIEFlkqSTK8BaAgAAAMACAAAAwDIQAAAAAFEAcFxoRIAAAEoAa8L" +
            "YM1arQMBkRU3WPvZovRerIKZ65ziSSwSE9ZZ2QBW5uT4oLyU5iENcTxAdAX+teoFvudwHwbBbVsF+y1Wf4rm+0npWzs9+C4djRxDJliMRNv21u3Nxj+zKrEl" +
            "OIH0wsnMH8rdEKyWS0em4Nef/q8aBZjkyY5ZuHYcT0vwClgSHsB1YBS6BZZgzwdNeIZ/NrBCJbuPvBujNvF0eE23kGYz32/7iIMdY6ZCHPnoKy6t+H3vSxx3" +
            "U4GnYEXWGFgpaoOhzs04EebCj5peOL+ZHr9x15Tv7xHb1wRTmMmMkiDlXjD0UX4N8hPF4x5P1cJ9RHsrVOVbMDPOwEwhV8K4e5bOogvCNyMsMEcf3qJuTCDz" +
            "Deg+cwiOc8eNQY71sEOpmnCg93T3G7UZF9mKmRqKROnP8I7nq8dti7BfGk7M4dY2sLUUf8hpVr2J75mR6EJNM3JVHT0d17EiqDWkaJY/iC+/HNPV9pfauv5a" +
            "bAAYxFWWvBc+PRkNiRMECEyR0UcxKi+18+dNG6QwVC/okO3zRhMatnbiPPF2QR9vUc+h56j09EnITe1j6cCZm68Qk07l0C8CZ2W1no+EPjebduIaWq439gOq" +
            "xVPDyX4PTaYP9k17WK4WIXCuZlS2YbE/xlgGmVS2+d9axJhK5NPPUg944oVvI829L8UVaa27UreEfc+IogL7jGYjXx4L/9WHUNDeTAvbcoWtGNaanS8co5CZ" +
            "cSzSz1M4rOB/zjC3c+5KdKDzsfVnvSnfHmM5DqjnN/Y4k3dGJXLl0XSXPQi0R8so8AAAAAECAdAJfhEYc8kP08cAyBWA08ayvwzSgAAAAAECAdAR/9RDBhxA" +
            "yDIYblsf//64k5lmexAjOiYs/Y9AAAAAAQIB0Bif/cRAYcS2R9cO31Ms/hk/qtKhmp4C/iA2znzmJmRA+DCACsfAAAAAAQIB0CCf/cQwGHMYDUYHJaCvBloO" +
            "swAAAAECAdAon/3EQGHE/uduVP461ceFrUZI7RicfxJ/wxnEtJ2STr/iYf/3rtztL9OSAAAAAQIB0DCf/cQwGHO1LIh/x0IoHI5h/gAAAAECAdA4n/3EQGHE" +
            "DMNOaocQN8cM5d8syyZjfVIx3eqNx+h7OjGe60z1HjLP/h9oAAAAAQIB0ECf/cQwGHH+55YTW1rPU2dX5II7gSMoF1uUofTe40XjheFCl5QLvujcvlxN8PXh" +
            "vunDlqxVgYf+fexnU1HukdlklMPEd673E9XKC9SZr00oKZTeeAAAAAECAdBIn/3EQGHMn0iJyMB0lgh//utJRfiZSN+ZPmJCivt9DOQAAAABAgHQUJ/9xDAY" +
            "cf3YKplqkIyRqIHcsrm9XsMFayrNBuQKiyP5Z88f+E4B46W9qoJhZe8bfnGfe/H83+sTqYJI3SA7e78t08ixhMpkLRJRQ89hAAAAAQIB0Fif/cRAYczHlFQ3" +
            "yyAcZMex/aDjk16L02GpNfbsf8CN7bKmD85QAAAAAQIB0GCf/cQwGHGjYzw53v/Xz1Pkg/6KW+fl8je7yVDPm9DdwiPbv+KMOILAId79QMPwUPqJAAAAAQIB" +
            "0Gif/cQwGHHR4TxB987wAAAAAQIB0HCf/cQwGHP+baO3g6gqNtK2deUWWaAYIbgAAAABAgHQeJ/9xDAYcWar9IUZ9x+/djLIy8EHQ4lxSRQc1rtPghEgRZEa" +
            "iEwxpybIZItEI0CIWi8I1HXp845vM8NnrvvE+7nL8par3mm5+eMTn1lfUPHPE9utQAAAAAECAdCAn/3EMBhx5SfrvXB/MZ527bbVsE9grP8vDQVz96IYUhbA" +
            "AAAAAQIB0Iif/cQwGHMxpqvtDe6NuyD/qDqpb6MdNppsROgtvLxYtnlrCKo47zjd27hrM+sjPGPFir//Htpt8xSFupNxNic5E3GS1fKm3m09Nhxj2muJe7uz" +
            "/W+L5ra6ZuvpOudaAAAAAQIB0JCf/cQwGHOjmQtWiy9pscOAf3AfX3V/5+BzJWBYOl4y4X4yGVIP5b2m0Se0pQAAAAECAdCYn/3EMBhzXLAqKeLug38+ZL69" +
            "KYjF7laNj9WXK9WA4Sn1kDCwDSC3RLgfJGnc5z3KETVyScTJjNN1l/3akNyb/UErSBQh35BaGnYfyeD9KqDHravlCrLxfPNcAAAAAQIB0KCf/cQwGHHBk9wv" +
            "2fkX7YBp/iK4zxsf0ID2RRBnq9fhnBiyjHE1xG1z8d97DIf53CCfuzOAAR+lKyIcYyhL3YDwAAAAAQIB0Kif/cQwGHHggbhPtz6wclXD6p0qOy2KCF+1PumB" +
            "zU/v8oaaFvIy5qy55EPgQu+oMj2E3bOw+bKgseZxjvyNJl0jCzFP9LH0/ozP38lF/cSamGlwFcqnv4V0qNAAAAABAgHQsJ/9xDAYc8+VHv7a0IgDCRF0dyuy" +
            "fWD7NJiEmsIDHvjF0YmlNts/wXubATgmmGAHzPc7hHVdE13Of/ybMTIVAQAAAAECAdC4n/3EMBhxyDNF+bMDfviShfIv3MPkrzEo31XTL77e1119DDOaOLrC" +
            "2Eqg2Q2OKv+eLW//S/8wD8RSZVEDgI/zUQE0H2UdLVjFVgnHgAAAAAECAdDAn/3EMBhzXQExMZtdN42ljxpp/1ivhUry8GYeJuP+p6KDg+XrX/9saPZRBsAx" +
            "60lZeBogQDz+6cLTw7w=",
        )
    }
}

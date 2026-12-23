package io.github.yuroyami.kiteffmpeg

/**
 * The fixture every backend's decode contract reads: 0.5 seconds of 64x64 H.264 High at 30 fps
 * (keyframes every five frames, two B-frames) and 48 kHz stereo AAC LC carrying a 1 kHz tone, in
 * MP4 with the title "KiteFFmpeg decode contract". H.264 and AAC because the web build decodes
 * those and not the MPEG-4 video in [ContractMedia]. Made by the ffmpeg 8.0 command line:
 *
 * ```
 * ffmpeg -f lavfi -i testsrc2=size=64x64:rate=30:duration=0.5 \
 *   -f lavfi -i sine=frequency=1000:sample_rate=48000:duration=0.5 -map 0:v -map 1:a \
 *   -c:v libx264 -preset slow -g 5 -keyint_min 5 -sc_threshold 0 -bf 2 -pix_fmt yuv420p \
 *   -bsf:v filter_units=remove_types=6 -c:a aac -b:a 32k -ac 2 -map_metadata -1 \
 *   -metadata title="KiteFFmpeg decode contract" -metadata:s:a:0 language=eng \
 *   -movflags +faststart -fflags +bitexact -flags:v +bitexact -flags:a +bitexact decode-contract.mp4
 * ```
 */
internal object DecodeContractMedia {
    const val SHA256: String = "12b1b76ddaca3b4088a2228840e29cec2866abbf22e5a08a36b85874b177f50d"

    val bytes: ByteArray by lazy {
        decodeBase64(DATA.filterNot { it.isWhitespace() }).also { decoded ->
            check(decoded.size == 9_549) { "Decode contract fixture size changed: ${decoded.size}" }
            check(sha256Hex(decoded) == SHA256) { "Decode contract fixture digest changed" }
        }
    }

    /** [bytes] with pixels of 64:45 in the container's `pasp` box alone. The video data still says 1:1 (#364). */
    val anamorphic: ByteArray by lazy {
        val changed = bytes.copyOf()
        val tag = "pasp".encodeToByteArray()
        val at = changed.indices.first { i -> tag.indices.all { changed[i + it] == tag[it] } } + tag.size
        check(changed[at + 3].toInt() == 1 && changed[at + 7].toInt() == 1) { "The fixture's pasp box is not 1:1" }
        changed[at + 3] = 64
        changed[at + 7] = 45
        changed
    }

    private val DATA: String = """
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
394R8fDc4Nm11tOfFfd5aXa4AAAAAAA4
"""

    /** One second of 32x32 MPEG-4 part 2 at 10 fps in Matroska, whose first picture is its only keyframe. */
    val matroska: ByteArray by lazy {
        decodeBase64(
            "GkXfo6NChoEBQveBAULygQRC84EIQoKIbWF0cm9za2FCh4EEQoWBAhhTgGcBAAAAAAACnBFNm3TAv4QyLUVaTbuLU6uEFUmpZlOs" +
            "gaFNu4tTq4QWVK5rU6yBzE27jFOrhBJUw2dTrIIBU027jFOrhBxTu2tTrIICgOwBAAAAAAAAUwAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAFUmpZqa/hFqKZDUq" +
            "17GDD0JATYCETGF2ZldBhExhdmZEiYhAj0AAAAAAABZUrmtAgb+E2kx3W64BAAAAAAAActeBAXPFiAAAAAAAAAABnIEAIrWcg3Vu" +
            "ZIiBAIaPVl9NUEVHNC9JU08vQVNQg4EBI+ODhAX14QDgibCBILqBIJqBAlXugQDsAQAAAAAAAAIAAGOingAAAbABAAABtYkTAAAB" +
            "AAAAASAAxI2IAFUBBAQUQxJUw2fVv4TO7JTUc3PMY8CLY8WIAAAAAAAAAAFnyJdFo4dFTkNPREVSRIeKTGF2YyBtcGVnNGfIoUWj" +
            "iERVUkFUSU9ORIeTMDA6MDA6MDEuMDAwMDAwMDAwAB9DtnVAzb+EblQVI+eBAKOggQAAgAAAAbMAEAcAAAG2EMCjlt/G234AAMJH" +
            "Lb+Ntv2jkIEAZAAAAAG2UeBHfwAAwm+jkIEAyAAAAAG2UsBHfwAAwm+jkIEBLAAAAAG2U+BHfwAAwm+jkIEBkAAAAAG2VMBHfwAA" +
            "wm+jkIEB9AAAAAG2VeBHfwAAwm+jkIECWAAAAAG2VsBHfwAAwm+jkIECvAAAAAG2V+BHfwAAwm+jkIEDIAAAAAG2WMBHfwAAwm+j" +
            "kIEDhAAAAAG2WeBHfwAAwm8cU7trl7+EK2qRh7uPs4EAt4r3gQHxggGt8IEJ",
        )
    }

    /** Two seconds of a 440 Hz tone, mono and 16 kHz: AAC in MPEG-TS. */
    val transportStream: ByteArray by lazy {
        decodeBase64(
            "R0AREABC8CUAAcEAAP8B/wAB/IAUSBIBBkZGbXBlZwlTZXJ2aWNlMDF3fEPK////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "//////////////////////////////////////////////////9HQAAQAACwDQABwQAAAAHwACqxBLL/////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "/0dQABAAArASAAHBAADhAPAAD+EA8AC2m8DZ////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////R0EAMAdQAAB7DH4AAAABwALKgIAFIQAH2GH/8WBAEr/8ASJP" +
            "KYw0eqVnj5r76gm4kiIkQda6r1bqu1cZ49xnsXWexfA9W9F615Tw3KehdhnqzktBTXXoO2f78/g1/r/Hoaadno2SpZJ9bKVSlUZX" +
            "YTYYyYyNI0jSTPM8wMDIgYGNmzcqJFLKbNm5ZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZeP/xYEASf/wBBJTa" +
            "CXVHAQARBLqyXVlOn/+j/7/jzeprX5//1f/f9euNW45//yf+v89a4l3v//H/5/4861JwEvGe555554JeTJ/Sl1aPKSdKmKnennen" +
            "nenne5p3p1KeTOc6nnuarP3qOffns/fQnSdkLb3NzvT870PO98vo98vp9GfI7zyfPZV9OfSPt0aiQMDAxIcyDZ//8WBADr/8AP7v" +
            "ISTxMznx4/j9H79PN3erXLtdXvqUEsrbYxUng/17nudzNU1ld1SqmkcBABIpwQsrCj8O6KEKqaEI3v7kPj4zB33hGT4MM/voGT4b" +
            "Gf3hGT4zDP76Bk+Mwd99CH/iawp/EsH28Lv/D+B5PCLH8U+A//FgQAw//AD0LxjOJiDJwZ6//v5//301vzyqTfWufHHHjrXYZ2em" +
            "vEacMcGr6+7Hu6+5nYS/c/Ig68KXprpdnYmdnAkmu5FwSikYGc2JAisRWLqHsUgsRSMLERSOCUWPgP/xYEAMf/wA8C8YzjQpwXFd" +
            "//3PRwEAMwcA/////////H/+6+KnXiKlda34kXdBnZ2eauaSaTGTRq49vq9tFVAmz2HMOfm27P8x7qpppslwLmzWiongZjEse6mE" +
            "4qJ4mcgmVIPWTLkGUqkbScXteP/xYEAMP/wA7C8Y1iYR0Vczv/+5/X//vprnzvEvn4nipffFgBgZGSxZdZN2b+zfn5ey6yHAJIky" +
            "NDSgDvzusuWdemV1tbGkXIrkFjCzHJIrpggyEVjZTgsQCLMUDSTi9vxHQAARAACwDQABwQAAAAHwACqxBLL/////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "/////0dQABEAArASAAHBAADhAPAAD+EA8AC2m8DZ////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////R0EANAdQAAC+jH4AAAABwAJogIAFIQAJ5mH/8WBADH/8" +
            "APQvGM4mIMnBXf/+mf/+dS2s3FV18ePUvOOOw7O1dNfXhTXjXf3dfdju666XIr7X78ndjW1bSM7ObsRu16w3+BSKqmhUwpGFQqlB" +
            "VTQkQUJpHAgsZmU0JF0otPD/8WBADL/8APAvINI0Gck6p7//3vz//3ki6qYu+u+7krjAERhBEF+1nTa7JjWttm21rziSnjml+lff" +
            "9p4HruBHAQAV8380bllllyhMoRaZFrGFI8skXIKmJIxM5RM/wJYVyqRhTNNOLef/8WBADL/8AOgvBFBLExDk3qTx//S/j//9xWpW" +
            "FXXl3lpdUEtfjUmgnEq6FPIq9Jw6DbAgCFye+QiwDx788s8s4WFJYWCJkioRVTwMpiZzlkFyCxBlMK0WkmewSxsxiZSgXTi0uP/x" +
            "YEAMX/wA6i8g0igZzU475//ze3//nWFsVbXXPhreuOQ0ykikikZJFJHrWEcBABbstjKZpUUkUgF+d/sGBsrmlJpIqREES9XVokWI" +
            "rEFyCx7iYIKJVZiiRVOKhFYgkY0jRTitwP/xYEAM//wA6i8g1iYZCOKD1//W3//H5kutr5458+ffvi8dYCiSiWmWkSps6LlWs61t" +
            "qzOzSiSjAAsB7YeADRJMOiTRJM6PRRroglbRFZLGyEWY2kyhAIrFWcuRe4nEIpkEz3E4tzz/8WBADV/8AOQvEHZ0EblCY1ON+v/+" +
            "Xf///VMJRwEAN2kA////////////////////////////////////////////////////////////////////////////////////" +
            "//////////////////////////////////////////////////////87l9a9d+UIHQBmndGf8yLzBB54dc2O+eE6Q+KAIOWNgrgC" +
            "m4o62h1rDNJowsGHm0ypFoHdbkgme6RUSLkFzAyxUIvPQvYuYEiiZ7BOLd9HQBERAELwJQABwQAA/wH/AAH8gBRIEgEGRkZtcGVn" +
            "CVNlcnZpY2UwMXd8Q8r/////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "/////////0dAABIAALANAAHBAAAAAfAAKrEEsv//////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////R1AAEgACsBIAAcEAAOEA8AAP4QDwALabwNn/////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "//////////9HQQA4B1AAAQIMfgAAAAHAAnaAgAUhAAv0Yf/xYEAM//wA7i8g0ioRDOLyzl//z/f//3rbjcVuV7a3yuZYBEEVGlR5" +
            "VG6ubrq2VzdSbKjKsbJFMbv4/MttFApoFMnGnnnnmn9epVKKidFyKRspFEiqVWQxpFEov4Z3AqmVCycXteD/8WBADR/8AOwvINYo" +
            "GczW56//q5//7uVviczNVrz6yTNa8AImSiSiSps6bOmxps6bbZtsSUScAGo6W0cBABkDyAdrnWsaKU8USUErZ2SRspRXILEGc9xI" +
            "JRWIs5Bng0kjRSgsYkiCRpJxX4D/8WBADX/8AOgvCFSGEblI35p7//8uf//+o3fKKz6cm+JAQiLEg2YVzj+0j4zF4yxmCyAooh+5" +
            "+xOYosZW4xXGK4Q3nPLCwsPC8HJIrpVTIrHOSgokDA9MIssVUivRBWg0HILCpCRzDGReeP/xYEANP/wA8C8gzigZvUIjcTJ4//r/" +
            "j//xqJzLrnjvRwEAGqXy4qroCCoKSKRNKTKk0qMqTZdXxalJGBQ3/MGqsZWGVhahghUPV1ftdX0njUIvbndZiDMVTKEFEqpkGQ2U" +
            "oHhA4AaFCKRpIr//8WBADL/8AOovINY0Gcjjm/n/+tX//umlFVK41zl5L1sNMtMtMtI1WLjYt+bOm43y7rclElGABbh8weACHOla" +
            "WflISEpQmaaNotAiqnRYimYEyiUAikYmaCge3TisUTKssVwtwP/xYEAM3/wA7C9HAQA7WwD/////////////////////////////" +
            "//////////////////////////////////////////////////////////////////////////////////////////8QUEkUDN6h" +
            "EZ1N8//6fz//v6mVKard6yZcZYTHpkseJHibOZr9Zb1vb6yfMjhMPbOtgt5kcifMnkFkDBtbVUixFpHcZzAkcwi0EgYGUwu+cxOD" +
            "n4C9gXUJqGMit0dAABMAALANAAHBAAAAAfAAKrEEsv//////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////R1AAEwACsBIAAcEAAOEA8AAP4QDwALabwNn/" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "//////////////9HQQA8B1AAAUWMfgAAAAHAAnmAgAUhAA8CYf/xYEANH/wA7i8g0iYZCOLhTn//J9f/v9oZaskkc3KnGAIjCRSR" +
            "3kZUmVRpSbKxwafVYcGFMrvPbbOVlt/K8r7byCeemeqFpEXtksLWMbOeWSLJFkqsxRki0kz/GdxcxM5jZoPcItDg//FgQAyf/ADy" +
            "LyDWNBnJ5uq9f/33/8iSVfMStTeWjjAEQRMtM1WLjYu2rNttdttdtk7plpksAMzNK0cBAB2F5AHS4llNobQwMDA0ucJlSKxFYwLH" +
            "LSLJRCKxVmKpns0oBBkMKZoEVOD/8WBADh/8AOwvINIoGgjapFzjvf/+f7f/7rlXmXO7uZJJtqwERjmO828+9fyJ/M59pfmZ8SfE" +
            "KM/b/LSe5z7S3tI4CyCyE5ZeploTtMi3KeJ65jZj3CCxEMD1z0DwzZTjPyyK0EhoNBQYgRyCBXDg//FgQA0f/ADmLyDWQ6Gs55//" +
            "rV//7vesveed44zWRwEAHuC6CSJSKSKRN1Y2Wpaud7x4IbKzghgUAPddh18MAUZC24ptx7YGerTV1fqrULkVDxG8MCZtJliK6WFk" +
            "Ma0VCL7Y7oUZCqRpEV+A//FgQAzf/ADwLyCqKwsU4vOa39v/8H3//k1V6zCm+r5kumuwIIg1VTVMtMtVN/J3Xc5VbttrnGQ58uLg" +
            "D/PJjhjJM7Ozs7PDs7EbtEi0UsLKY0iqZZOIRZyDMcwi+UTiFVyCRUL8//FgQAz//ABHAQA/WAD/////////////////////////" +
            "///////////////////////////////////////////////////////////////////////////////////////////wLyFnNw1n" +
            "v//V+3//zV0qrneq6ybtUugIIjFEvsvvP3o0TR6Dj2lfzC3izOcDkeaZztHWRyI7xRD7z4NrabUyhF653XrlGc5KcWkmWTwJEXhm" +
            "kReyTosYljEmaZFXgEdAERIAQvAlAAHBAAD/Af8AAfyAFEgSAQZGRm1wZWcJU2VydmljZTAxd3xDyv//////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////R0AAFAAAsA0AAcEAAAAB8AAqsQSy////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "//////////////////9HUAAUAAKwEgABwQAA4QDwAA/hAPAAtpvA2f//////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "/////////////////////////////////////////////////////////////////////0dBADAHUAABiQx+AAAAAcACcYCABSEA" +
            "ERBh//FgQA1//ADoLyDWU5pSs//z1//4kpVJkuU54ulaARIiRSRkQwQ4HYJciX4rGws5EuEAeq4D2SdAL7jiBuRvqCigRoEYa2tx" +
            "a2SKhFvk8TIVWPKJRVTLGFMwrRezSi/iJ9wO4uVTPmyLS4D/8WBADN/8APAvINY0Gcl+c58f/8p//JdXXW8ZdXMqWrrYCIwmWmWt" +
            "rttrwmbra7ajVYtUikiMRwEAEQDNrehrwCCtSVN/xhwMSBgY2k6Nkgi1iCZRmMaRUgEUiiRspH+JKC5FYwJGiRW4//FgQAyf/ADo" +
            "LyFEM4ovnv/+x/b//eml5fOW1muUS6ARIlElEx4saLfqb/e796v73G8+8Jzi/8++dztBX3r7z7x4u6KLlEgmkReeJYWYqmctKCpB" +
            "coylWcoke2SqFFyKRQi0OP/xYEANX/wA7i8IUEshwUIjOld//0/f//xqbusvmLumS5Uoc7xHAQAS95pYZEt67sLu45fA08iWhAAQ" +
            "uU37OXgEiO9gY2BjMR/9ng1dXFq98qReslFYoke4nBUgEFyjLFzEoL8ZK4CxdYuHAinw//FgQAy//ADwLyDWKBjN1M3v//lX//u1" +
            "JmXmsvrvm73q4BBEFpmkTSqarJlSarJauaVFploAAz6J8UOAHC2tVRpUaSKQRQ/y/lJliuRcDCzl2c2JF1IBFYuoXILEQwqk0j1E" +
            "WPj/8WBADL/8AOovIWcy60cBADNgAP//////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////M//vf9P/92o38dlM11Xv0zUwCCkSUSUiVFjRZ0WNW35t" +
            "dW37195znvM7xnO7/FfvX7x3n3jvbW1RkjtV2kW5TwMxRYqnFUiFFzA8ODlpntEyRhZQkWC/R0AAFQAAsA0AAcEAAAAB8AAqsQSy" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "//////////////////////9HUAAVAAKwEgABwQAA4QDwAA/hAPAAtpvA2f//////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "/////////////////////////////////////////////////////////////////////////0dBADQHUAABzIx+AAAAAcABDYCA" +
            "BSEAEx5h//FgQBC//AEWTxh2ZhlJl7rf5/T/354SLu6uSRe+kGWUGueefSV8mNrg8Haz7KIRhpDzj9JBKc4wqCLipo4a3V2CCePT" +
            "PPNSjLLKITD7fa5Pz+Zh9vsQ+fz3j7fYh2fOMeH2IdnzjHh9rhZ894w2gSfP5jC8ADrGHhciT5xg/2uEnzjB+P/xYEAOn/wBCJWx" +
            "iqKilVlyeuFg7f/3f9/v54luRwEANVQA////////////////////////////////////////////////////////////////////" +
            "//////////////////////////////////////////8//z7/8wS/+v/9b/YXcgk0NwHY8Htezk4OSKgoqIoqIoqCiMUAQRAKdrsf" +
            "NXKVC/v+Xw+/9+f/rz/nzp508On9PDp/TySoJE8MxN4ceTDZm83x8fHx8cD/8WBAAZ/8ARiBtHA=",
        )
    }

    /** The same tone as Opus in Ogg, with a page for every 100 ms. */
    val ogg: ByteArray by lazy {
        decodeBase64(
            "T2dnUwACAAAAAAAAAAAAAAAAAAAAAEkq9qABE09wdXNIZWFkAQE4AYA+AAAAAABPZ2dTAAAAAAAAAAAAAAAAAAABAAAASZW+VAEu" +
            "T3B1c1RhZ3MGAAAAZmZtcGVnAQAAABQAAABlbmNvZGVyPUxhdmMgbGlib3B1c09nZ1MAAMASAAAAAAAAAAAAAAIAAACp0uwdBRcW" +
            "ExAQCIMQJdAc/fyK5AN7h/goHSxXa+VSmxAIo0Dn/y/8jyiI8xyJimtk9n+BUHH4CJ1frvwGRj2j/WusGBaxo5MI5AidX7B3Mqpc" +
            "S5k5XCeTteEInV+wdzKqXpAEOlKbyxSZT2dnUwAAgCUAAAAAAAAAAAAAAwAAAPFe4bgFEhAQExEInV+wdyyx9iyspD/Ni2ZvUIAI" +
            "nV+wdzKqVptrzmE0rj9PCJ0ATPIJxZWQF2YzNqO6zQickCvjTlp4HKH09UhVLBSjlCAInJAr405aevsJIKyfdNyAqE9nZ1MAAEA4" +
            "AAAAAAAAAAAAAAQAAACIMew8BRITFhASCJyXeOCHVn0nTrVkXiDkP9N2CJyQK+NOWngRfsRBhLlUKXb4gAicl3jgh1Z9GakyM8lg" +
            "U2G3IFCGPcAInJAr405aeiaS+KXy94o+CJyQK+NOWnr7CDDN2A1pj2MIT2dnUwAAAEsAAAAAAAAAAAAABQAAACXhFKgFDxMPEw8I" +
            "nJAr400dELWnHwREwwIInJAr405aeigIQMdxgR2hNM6ACJyMmgQBGQ27L6y1Nod6CJyQK+NOWnhMDfQQ51N7N+bwwAickCvjTlp6" +
            "5I8Fa3O86E9nZ1MAAMBdAAAAAAAAAAAAAAYAAAAxenD4BQ4PDhEZCJyQK+NNHQ5wIouyLCwInJAr405aeBGAWShDZ/AInIyaBAEZ" +
            "Dbsm/ez2oAidagSx5bMh17v4rr4smjWACJ2ezK5gjt9orKnWrSLse8pV5+FIHy97Mk9nZ1MAAIBwAAAAAAAAAAAAAAcAAADXg9QH" +
            "BQ4SERgWCJ5NZAUBQCN/i9toU3AInWoEsb/gH+H2o343abKu0iAInWoEseWzIO11n/WdoaR+xwidhKzSH0DxPC4czE7YTiCddFbr" +
            "x8EPHAieqA78BkZHMlN80fBLZNi3pf/QckBPZ2dTAABAgwAAAAAAAAAAAAAIAAAAd1cihAUOEg4PEAg4IvWeMT2C0p5em0P4CDgf" +
            "tqKedoG9OdfgB/mbtmp4CDgi9Z4xOODQ8BkKaqgIOCL1njExBbymjVZE+UoIOCL1ni8ylAxXKRSQY5E4T2dnUwAAAJYAAAAAAAAA" +
            "AAAACQAAAPXE0EwFERENDxAIOCL1ni7vXNdQjE2umNxUIAg4H7ainnaBqNr/03i7JQWoCDgi9Z4xOKeNELKngAg4IvWeMTDC+I0A" +
            "Owl2egg4IvWeLzINsbOXxgr2OuxPZ2dTAADAqAAAAAAAAAAAAAAKAAAAxyeaEwUOEQwREgg4IvWeLvt6DWArOnF4CDgftqKeS19T" +
            "r5OuVuPVleAIOCL1njE4uJ1ipXgIOCL1njE9tnKvCc4S97luMAg4IvWeL1vcqCQ+4BA5UFj9wE9nZ1MAAIC7AAAAAAAAAAAAAAsA" +
            "AAAz85PFBQ4SDA4QCDgi9Z4u+3oNYCs6cXgIOB+2op5LX1Pp+WoB1L7E9kAIOCL1njE4q6SSv3IIOCL1njEw1vhb5VR86Ag4IvWe" +
            "LzJv+PUwTCS64zhPZ2dTAABAzgAAAAAAAAAAAAAMAAAAkxQHTwUREg0PEAg4IvWeLvuJgGyhtQJdBd0gCDgftqKeTsTU3FjAQSLk" +
            "4X/uCDgi9Z4xON+5WOpLJQg4IvWeMTD5x2XAv+hy+Ag4IvWeL1t9pi3okRXLO+BPZ2dTAAAA4QAAAAAAAAAAAAANAAAAqakMygUQ" +
            "Ew0OEQg4IvWeLu9LmGQ9vrwjzYAIOB+2op5O7oiB5CdfSuOiVrOwCDgi9Z4xOJtr9nISAgg4IvWeMTC/vK637VYICDgi9Z4vW9yl" +
            "x6jDowrENqBPZ2dTAADA8wAAAAAAAAAAAAAOAAAAnWxlaQUPEQ4ODwg4IvWeLvuI5hvkTIdegAg4H7ainktfU6+Trlbj1ZXgCDgi" +
            "9Z4xOOBUo3vIIGAIOCL1njEwgEU00dwQ1wg4IvWeLzFa599kuj9agE9nZ1MAAIAGAQAAAAAAAAAAAA8AAADr8WLPBQ8RDg8QCDgi" +
            "9Z4u+4quyebaW+4uCDgftqKeS19Tr5OuVuPVbiAIOCL1njE5CVDIvXk2gAg4IvWeMTDLCg22Pw2W2Ag4IvWeLzJrZFTRDV5YOSBP" +
            "Z2dTAABAGQEAAAAAAAAAAAAQAAAAH3x+cQUPEg0PDwg4IvWeLvt7V8Sju91LYAg4H7ainnlXpSxh7fXJMRqmWAg4IvWeMTioFIBv" +
            "bKIIOCL1njEw1vTmEu1JrigIOCL1ni8xzR07VTa7S95PZ2dTAAAALAEAAAAAAAAAAAARAAAAfQjTDwUQEg0PDwg4IvWeLvrThJuz" +
            "VVv9wkAIOB+2op5rmLbX3Xn6QVi1m8QIOCL1njE4p40QsqeACDgi9Z4xMMNo8mgSQjcgCDgi9Z4vMfEVCPfsK1FsT2dnUwAAwD4B" +
            "AAAAAAAAAAAAEgAAALhySTMFDxINDw4IOCL1ni77iqX428ki20IIOB+2op5L6s3AoySeOix0H2AIOCL1njE4usPqWtAgCDgi9Z4x" +
            "MQpOWd/KGOd5CDgi9Z4vMXnArGzYyMBPZ2dTAACAUQEAAAAAAAAAAAATAAAAOteUIgUPEg0QDwg4IvWeLvuKpfjbySLbQgg4H7ai" +
            "nk7E1NxYwEEi5OF/7gg4IvWeMTig/edFDIgIOCL1njExCh90VXNWl4sQCDgi9Z4vMqDRPpgSlJC+T2dnUwAAQGQBAAAAAAAAAAAA" +
            "FAAAAKuZ0hQFDhIMDxEIOCL1ni77eg1gKzpxeAg4H7ainktfU+n5agHUvsT2QAg4IvWeMTiowxf3XAg4IvWeMTD5xuFVtsIXgAg4" +
            "IvWeLzKII29VJn7XP+EgT2dnUwAAAHcBAAAAAAAAAAAAFQAAAD+zOwcFERINEBIIOCL1ni77SudhUREiSzURYAg4H7ainktfU+n5" +
            "agHUvsT2QAg4IvWeMTiatpy5k7oIOCL1njEw3pSei4CUgonQCDgi9Z4vMogQDc27/bMp90vAT2dnUwAEOHgBAAAAAAAAAAAAFgAA" +
            "ALvI8qQBDAgGJurAAhzgVJQ85A==",
        )
    }

    /** Where a packet begins in the middle of [transportStream]. */
    const val TRANSPORT_STREAM_MIDDLE: Int = 188 * 20

    /** Where a page begins in the middle of [ogg]. */
    const val OGG_MIDDLE: Int = 1286

    /** [media] with [zeros] zero bytes put in at [at], as a recording with a missing piece has them. */
    fun damaged(media: ByteArray, at: Int, zeros: Int): ByteArray =
        media.copyOfRange(0, at) + ByteArray(zeros) + media.copyOfRange(at, media.size)
}

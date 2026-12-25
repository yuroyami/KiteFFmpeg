package io.github.yuroyami.kiteffmpeg

/** An H.264 stream whose pictures carry user data (#568), and two recordings in one transport stream (#583). */
internal object FrameDataFixtures {
    /**
     * Four pictures of a moving test pattern from x264. The first carries two user data messages, x264's own and
     * [MESSAGE], which FFmpeg's `h264_metadata` put there. The file is an MP4, which every build reads.
     */
    val H264_WITH_USER_DATA: ByteArray by lazy {
        decodeBase64(
            "AAAAIGZ0eXBpc29tAAACAGlzb21pc28yYXZjMW1wNDEAAAAIZnJlZQAACPltZGF0AAAAFmdkAAqstCE2AiAAAAMAIAAABkHiRNQAAAAE" +
            "aO8PywAAApIGBf//atxF6b3m2Ui3lizYINkj7u94MjY0IC0gY29yZSAxNjQgcjMxMDggMzFlMTlmOSAtIEguMjY0L01QRUctNCBBVkMg" +
            "Y29kZWMgLSBDb3B5bGVmdCAyMDAzLTIwMjMgLSBodHRwOi8vd3d3LnZpZGVvbGFuLm9yZy94MjY0Lmh0bWwgLSBvcHRpb25zOiBjYWJh" +
            "Yz0xIHJlZj0xIGRlYmxvY2s9MTowOjAgYW5hbHlzZT0weDM6MHgxMTMgbWU9aGV4IHN1Ym1lPTIgcHN5PTEgcHN5X3JkPTEuMDA6MC4w" +
            "MCBtaXhlZF9yZWY9MCBtZV9yYW5nZT0xNiBjaHJvbWFfbWU9MSB0cmVsbGlzPTAgOHg4ZGN0PTEgY3FtPTAgZGVhZHpvbmU9MjEsMTEg" +
            "ZmFzdF9wc2tpcD0xIGNocm9tYV9xcF9vZmZzZXQ9MCB0aHJlYWRzPTIgbG9va2FoZWFkX3RocmVhZHM9MSBzbGljZWRfdGhyZWFkcz0w" +
            "IG5yPTAgZGVjaW1hdGU9MSBpbnRlcmxhY2VkPTAgYmx1cmF5X2NvbXBhdD0wIGNvbnN0cmFpbmVkX2ludHJhPTAgYmZyYW1lcz0wIHdl" +
            "aWdodHA9MSBrZXlpbnQ9MjUga2V5aW50X21pbj0yIHNjZW5lY3V0PTQwIGludHJhX3JlZnJlc2g9MCByY19sb29rYWhlYWQ9MTAgcmM9" +
            "Y3JmIG1idHJlZT0xIGNyZj0yMy4wIHFjb21wPTAuNjAgcXBtaW49MCBxcG1heD02OSBxcHN0ZXA9NCBpcF9yYXRpbz0xLjQwIGFxPTE6" +
            "MS4wMAAFIghvNpO3s08sllMhSS/u5bhkcm9uZSA1Mi41TiAxMy40RQCAAAAD+GWIhB3/0qz90JvZtubZvv5wbRTHx4eiuqFrWVTkRYSC" +
            "dnBWFOLABKzVkspNLbD4Cg3n0eRNLsnrbRwqliPTRU02l74gRW1VZ0HtmiDbIJYIp6oGkdKBpv1HRrV033jI0+j4njh/6T645hM0TF+x" +
            "LsbTNLmBJ3sQURQMdmB/6V6Cxw3sK6ADYytS1cC85blV0lIwsG2wRCc+ot110WbUW7BF4Qh7882N8N8Tf4R9SRG+uo8dvGo3Vc2xejDw" +
            "Jmv/X9OQkM6BFvGYCSnGtknKnwbfh2lag7NrgUiivEbrAkkjH959JzKsiP6VJEVKofYfgC9MiIJ9tnPwDauMPht47w1YqSbN4wEjl7mS" +
            "NgJq24SSS175XA4f4HfTTqR1T38YwSQ4FK8tfkl505B7RcvN8sK4tsf/qwInAIsm8krVh0LlY3GJi/pD9G47/mq+XVMqnNpVNs8mQ2WY" +
            "/D+eiPBsTvL7p8rP0Nt7U7v+rslA37RJD6Sf+f3wlEe03IPzAz9V6GbpE9fnnFhABFPr7d5bGRn+9NlgCv+gL2uDiGzPLjOqOXy6qL+4" +
            "ZYlo35z//fh1DKaVMWJqchxeDBqgHPLHkJOsTdwoukFvncKqDHtttbUwD+8WaDkn1dERsYdt7zlBjb0p4Lt2oZfsx/T1WEmRm59DV+kx" +
            "jk49kz1FP+smQlAlQUjTP4pIq5qRn2CFskSp4NjIvEsHTT9KPRSb5zV4cOUbPvK5vfzwGenzfcfhvKZQXVUvR4tETkKkSsU0snp8kCvw" +
            "x4Qx0DCSBD+6FPuNtMUQzMIEn2rJpaFzAOoCPsuJD7KWGxuk8jeqP+IX3vBWlGJfD85z+5jmc3kmnxLNqnk+j7i0nu51uSyPJwy99BNj" +
            "ITO9FOGvuHiv9Rxlkb4rvX8TWuPTOmVs+1DrL8sxLMZXYz1JOMtfK+UyMLyCtU/0GG5rXhFTk69V4CQygZQkgThyUA+8rw73EGwKBjo1" +
            "sTsGLgIOFKpHv3mHJICNYg4j+i0tvLTxoOT6cQIN6TWScvkDqAV1Xa8Veuw5u33AeFkWwg+Apa+j6XQyHdof5ySZjG2V0jtu9lwv73oJ" +
            "OnpmAiCtrOLTI+JKckUnyzoSIYMYT/cn/yoARFdXYMDUVizdb/Nw7iKDKr0YNIxDVAkkbl+x+crJ+BZnWEpJG5ZO5tOQSD+3Ih+908BO" +
            "HS0KBlBKEN28SueGDcZsUrXpbnvrEuZQ/ITPlmRpp8P7UuY+VZz7AQfy0N8nM0xql7iVHDwJot66v2hhz9iR4NtQxYJV1elIK4Bmivcp" +
            "90mmosztynAY8PTnFAI+Hp59TlwjzHX5jsMDzqhj3U8ER64xqLdRINNG/LbIbVXxAAAAukGaJiEPlHsL7Q7eQyVLyBktzVUai/96/9QY" +
            "/HNxBiyEYisezV5oOPb6OpgLygrf6DAlb3kZZ9W+9lEVCBECJ6P5A/I2NsFvl+b0J6HcAeolQpbp5Lp06XKXb3debIRQqksAL50ExBCQ" +
            "/cq7yCpj+pR+qznPkcZ/BHW0VUmnEOiJXOCkH5cdgYGCwR4xPwhaTiY/EV2x/KN79KGGtr8m6noPK3g1JP+LBndA9227BKBnZiCulutQ" +
            "YuzngAAAAMZBmkYhL9Gv9oYV0x8CRNvvzIrBQ9NjevIGdRSEVZXiWbBKaSkga4xzJwlyeM3XJH+ndWiYVB03kLG06pLI2P3u3jjd8Cdt" +
            "lf/hv//rJbU+uU0wMwm6acyz/hYCosmd3M5Jd/orztkjJRO98VIvw+YUn/cO9oPDlHEJ+NNk+KnqMpYc3XTNH/5kgm1xrvtv9+sqDe8x" +
            "hsgUruONWmVNvL31OLv+uGeOnH/si1VFrqkAVa7CQc1hh1iOpswrX/xV9Jfa+/+SkhkAAACxQZpmIW/VWdYk9M2oSevLb//8KNQE9+m0" +
            "yd/pXh/J019YG1vYfTmYfrvBi+WE4ZFSZXjISmiZ/bhpWDs5Nphewv7KJgUgnkCg0SSVhHLBSu96dzr2/ZXnJMGatHy+KPS0L/6QQbTS" +
            "UNJqpuzgcEqyC1i1T1C2H77Dl8hfoKcGJj4pQzwYeEXHpzGQ2ZGfLqNVP2H/UFQf8TyezPGaHCTrZ/rhGLuSseN3K+jR8BoZTEuIAAAD" +
            "EW1vb3YAAABsbXZoZAAAAAAAAAAAAAAAAAAAA+gAAACgAAEAAAEAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAA" +
            "AAAAQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAIAAAJgdHJhawAAAFx0a2hkAAAAAwAAAAAAAAAAAAAAAQAAAAAAAACgAAAA" +
            "AAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAQAAAAABAAAAAQAAAAAAAJGVkdHMAAAAcZWxzdAAAAAAA" +
            "AAABAAAAoAAAAAAAAQAAAAAB2G1kaWEAAAAgbWRoZAAAAAAAAAAAAAAAAAAAMgAAAAgAVcQAAAAAAC1oZGxyAAAAAAAAAAB2aWRlAAAA" +
            "AAAAAAAAAAAAVmlkZW9IYW5kbGVyAAAAAYNtaW5mAAAAFHZtaGQAAAABAAAAAAAAAAAAAAAkZGluZgAAABxkcmVmAAAAAAAAAAEAAAAM" +
            "dXJsIAAAAAEAAAFDc3RibAAAALtzdHNkAAAAAAAAAAEAAACrYXZjMQAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAABAAEAASAAAAEgAAAAA" +
            "AAAAAQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABj//wAAADFhdmNDAWQACv/hABZnZAAKrLQhNgIgAAADACAAAAZB4kTU" +
            "AQAEaO8Py/34+AAAAAAQcGFzcAAAAAEAAAABAAAAFGJ0cnQAAAAAAAG/EgABvxIAAAAYc3R0cwAAAAAAAAABAAAABAAAAgAAAAAUc3Rz" +
            "cwAAAAAAAAABAAAAAQAAABxzdHNjAAAAAAAAAAEAAAABAAAABAAAAAEAAAAkc3RzegAAAAAAAAAAAAAABAAABrQAAAC+AAAAygAAALUA" +
            "AAAUc3RjbwAAAAAAAAABAAAAMAAAAD11ZHRhAAAANW1ldGEAAAAAAAAAIWhkbHIAAAAAAAAAAG1kaXJhcHBsAAAAAAAAAAAAAAAACGls" +
            "c3Q=",
        )
    }

    /** What the message says after the 16 bytes of its UUID. */
    const val MESSAGE: String = "drone 52.5N 13.4E"

    /**
     * Two recordings of one second each, one after the other: MP2 in MPEG-TS, a tone of 440 Hz and one of 880 Hz.
     * Both start their clock at the same time.
     */
    val TWO_RECORDINGS: ByteArray by lazy {
        decodeBase64(
            "R0AREABC8CUAAcEAAP8B/wAB/IAUSBIBBkZGbXBlZwlTZXJ2aWNlMDF3fEPK////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "//////////////////////////////////////////////////9HQAAQAACwDQABwQAAAAHwACqxBLL/////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "/0dQABAAArASAAHBAADhAPAAA+EA8ADXhkRc////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////R0EAMAdQAAB7DH4AAAABwAWogIAFIQAH2GH//RjEU2g0CSaP" +
            "/8xBq3ZvJ/WPSXCTafWXV73rYtj5bHzWta971sWx8tj5rWtc7i+2k1Y/mWElC4WTl2fLY+a1raPUJC4HIzTMbGORdV1G89lujJdo" +
            "OkUstkGhkDmQzGRyZWxLNYqcsx2HqKDZOhgMZkbDwul1lSOQ5W10G2ITKtkIiSTTfPQ8Mskp0+izMq3//RjEU2iyCSaqqqMQ1yy1" +
            "0w1HAQARtdS0fR5cPHRYlw74VkRwt6QvMQ5hhnodEESE81nkeq10RlSCXPnO2ogbaPsKVHuQU5LKL03o8EUkTpjojM2F1ttSCN0W" +
            "xC0gYWJ0K5P4PXPjaKW7haCCZDV8+geqM3qzH61UoMSog73F0Ldx4UpQzKDbHSIiTCj98/DaR2gA//0YxFNosgkmqqqjENcstdMN" +
            "tdZH2+4T0iOyoxtOD0cCNUoVEKqNvDC2iStaBsMMYSzrE60xkzjzm0cBABJMM8Q8LJquD5z6GhMko9QkKwltOg2qhHIuq6GOc9lq" +
            "Ml2g6RSzSwaUMpzIZjI5MrKlbNY5yzHYeooXs4cMEMyNh4XS6yJGuQpbXQbYhMrGQtETZpvkAP/9GMRTaLIJJqqqoxDXLLXTDbXX" +
            "oeGWbU4c+kMyrS0fR5cPHRYlw74VkRwt6QvMQ5hhnodEESE81nkeq10RlSCXPnO2ogbaPsKVHuQU5LKL03o8EUkTpjojM2F1ttSC" +
            "N0WxRwEAEwtIGFidCuT+D1z42ilu4WggmQ1fPoHqjN6sx+tVKDEqIO9xdC3ceFKUMyg2xAD//RjEU2iyCSaqqqMQ1yy10w2110iI" +
            "kwo/fPw2kdqR9vuE9IjsqMbTg9HAjVKFRCqjbwwtokrWgbDDGEs6xOtMZM485tMM8Q8LJquD5z6GhMko9QkKwltOg2qhHIuq6GOc" +
            "9lqMl2g6RSzSwaUMpzIZjI5MrKlbNY5yzHYeooXs4cMEMyNh4XS6yJFHAQAUrkKW10AA//0YxFNopAkmiqqjEONeMstdMNtdW2IT" +
            "KpELXUk03z0PDLEicPELMyrS0fR4CvHXaDh3wrIjhgYheyomGGeh0QRITzd0r1WuiMqQS586IzIG2j7ClR7kFXj1F6b0eCKSJ0y6" +
            "jM2F1ttSBBUW3XJAwsToVyowevs4opbuFoIIWtX3TL1Rm9WY/SClCTOIO9wA//0YxFNopAkmiqqjENeNcstdMNtdRdC3ceFKYntB" +
            "tjpEREcBABWYUfvvBmkdqR9vuE9ImE2Y2nB6OBGqUKus6NvDC2iS3aBt1IwlnWJ1pglnHuoDDPEPCyazo+d4FQmSUeoSGVS27EGq" +
            "hHIuq6GOc/V0ZLtB0ilmlg0xIHMhmMjkysqVvEVOWY7D1FC9nDuhjMjYAP/9GMRTaKQJJoqqoxDjXjLLXTDbXUeF0urqRt1ytroN" +
            "sQmVSIWupJpvnoeGWJE4eIWZlWlo+jwFeOu0HDvhWRHC3pC9lRMMM9DoRwEAFoIkJ5u6V6rXRGVIJc+dEZkDbR9hSo9yCrx6i9N6" +
            "PBFHC6ZdRmbC622pAgqLbrkgYWJ0K5UYPX2cUUt3C0EELWr7pl6ozAD//RjEU2ikCSaKqqMQ141yy10w211erMfrVShJnEHe4uhb" +
            "uPClMT2g2x0iIkwo/feDNI7Uj7fcJ6RMJsxtOD0cCRyoVdZ0beGFtElu0DbqRhLOsTrTBLOPdQGGeIeFk1nR87wKhMko9QkKwlt2" +
            "INVCORdHAQA3CQD//////////1XQxzn6ujJdoOkUs0sGmJA5kMxkcmVlSt4ipyzEAP/9GMRTaLIJJqqqoxDXLLXTDbXXYeooXs4c" +
            "MEMyNh4XS6yJGuQpbXQbYhMrGQtETZpvnoeGWbU4c+kMyrS0fR5cPHRYlw74VkRwt6QvMQ5hhnodEESE81nkeq10RlSCXPnO2ogb" +
            "aPsKVHuQU5LKL03o8EUkTpjojM2F1ttSCN0WxC0gYWJ0K5P4PXPjaKW4AEdAABEAALANAAHBAAAAAfAAKrEEsv//////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////R1AAEQACsBIAAcEAAOEA8AAD4QDwANeGRFz/////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "//////////////////////////////////////////////////////////9HQQA4B1AAALpUfgAAAAHABaiAgAUhAAnVgf/9GMRT" +
            "aLIJJqqqoxDXLLXTDbXXhaCCZDV8+geqM3qzH61UoMSog73F0Ldx4UpQzKDbHSIiTCj98/DaR2pH2+4T0iOyoxtOD0cCNUoVEKqN" +
            "vDC2iStaBsMMYSzrE60xkzjzm0wzxDwsmq4PnPoaEySj1CQrCW06DaqEci6roY5z2WoyXaDpFLNLBpQynMhkAP/9GMRTaLIJJqqq" +
            "oxDXLLXTDUcBABm11jI5MrKlbNY5yzHYeooXs4cMEMyNh4XS6yJGuQpbXQbYhMrGQtETZpvnoeGWbU4c+kMyrS0fR5cPHRYlw74V" +
            "kRwt6QvMQ5hhnodEESE81nkeq10RlSCXPnO2ogbaPsKVHuQU5LKL03o8EUkTpjojM2F1ttSCN0WxC0gYWAD//RjEU2iyCSaqqqMQ" +
            "1yy10w211J0K5P4PXPjaKW7haCCZDV8+geqM3qzH61UoMSog73F0Ldx4UpQzRwEAGig2x0iIkwo/fPw2kdqR9vuE9IjsqMbTg9HA" +
            "jVKFRCqjbwwtokrWgbDDGEs6xOtMZM485tMM8Q8LJquD5z6GhMko9QkKwltOg2qhHIuq6GOc9lqMl2gA//0YxFNosgkmmqqjENtc" +
            "stdMNtdQ6RSzOwaUMpzIZjI5MoolbNY5yzHYeooNk4cMEMyNh4XS6ypGuQpbXQbYhMq2QtETZpvnoeGWSU4c+kMyrS0fR40PHRYl" +
            "w74VkRwtqQtHAQAbzEOYYZ6HRBEhPNZ5HqtdEZUglz5ztqIG2j7ClR7kFOSyi9N6PBFJE6Y6IzNhcP/9GMRTaKQJJoqqoxDjXjLL" +
            "bTDbXVbbUgQVFvtyQMLE6FcqMHr+OKKW7haCCFrV/wy9UZvVmP0gpQlTiDvcXQt3HhSnx7QbY6RESW6fv7i4KdmR9vuPFImI2Yen" +
            "B6OBGqWzuOaKvDC2iTAqVvFIwFnWJ1pgunD+OTEPkPCyafY+fw3Qmm0eoSGVQUcBABxvg9q8xAD//RjEU2ikCSaKqqMQ141zy20w" +
            "221yLquhjnP1dGA64dIpZVVFMbm5IWjI5MrILb3FTVmOw9RQvs47CQw42HhdLo8jdEcrDeDbEJlpCCviSbL26HhliROH8GGZhxaP" +
            "o8A0bvkxxr5VkRwt6PvZUTDGHQ6IImZ5viV7LORGVIJI4diaFHbR9hSpAB6oreitNAD//RjEU2ikCSaKqqMQ414zy20w2216PBFM" +
            "G2fdSGHC622pRwEAHQIqiT05ImLSdCuVGj1fHtFUjwtBBBtq/4FfONnqzH61TISpxB6uLoW7o0pT29olsNIiJLdIX9xcFOzI+33H" +
            "iaTEbMPTg9HAkcFJ3HNFXhhbRJgVA3ikYDLrE60wXTh/HJiHyHhZNPsfP4boTTQA//0YxFNosgkmqqqjENc8ttMNttaPUJCsB7T6" +
            "Nq8xyLquhjnPYajAdcOkUsqqikbKuSFoyOTKyC216Oasx2HqKF9nHDJDDjYeF0tHAQAerajcwDVhvBtiEyshBU+tmy9uh4ZZtTh0" +
            "MQzMOLR9HlwjdPyXGvlWRHC3o+8NDmGMOh0QRMzzWwR7LORGVIJI4c8aijtoAP/9GMRTaLIJJqqqoxDXPLbTDbbU+wpUgA9Tpsor" +
            "TejwRS5tnxEww4XW21IJJRJPTSJi0nQrk/g9VnNoqkeFoIJkNX0MB842erMfrVMg7aiD1cXQt3RpSlrMolsNIiJLdIX2MOCnZkfb" +
            "7jxNJGajD04PR0cBAD8JAP//////////AjVFJxCqirwwtokt6gbMLWAy6xOtMZM4c+tMQ+QA//0YxFNopAkmqKqjENc8tcttMNtt" +
            "Q8LJquD5/DdCabR6hIVgPb4PavMci6roY5z9XRgOuHSKWVVRTG5uSFoyOTKyC3dxU1ZjsPUUL7OOwkMONh4XS62o1xHKw3g2xCZW" +
            "QhT4kmy9uh4ZZtTh/BhmYcWj6PLhG75Mca+VZEcLej72VEwxh0OiCJmeb4leyzgAR0AREQBC8CUAAcEAAP8B/wAB/IAUSBIBBkZG" +
            "bXBlZwlTZXJ2aWNlMDF3fEPK////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "//////////////9HQAASAACwDQABwQAAAAHwACqxBLL/////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "/////////////////////////////////////////////////////////////////0dQABIAArASAAHBAADhAPAAA+EA8ADXhkRc" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////R0EAMAdQAAD5nH4AAAABwASIgIAFIQAL0qH//RjEU2ikCSaoqqMQ1z1y120w221RGVIJI4jiaFHbR9hSpAB6" +
            "oreitN6PBFLm2NdSGHC622pBJKJ/TkiYtJ0K5P4PV8e0VSPC0EEyGr/gV842erMfrVMhKnEHq4uhbujSlPb2iWw0iIkt0hx3FwU7" +
            "Mj7fceJpMRsw9OD0cCNUUncc0VeGFtElvUFeKRgMuAD//RjEU2iyCSarqqMQ1zyz20xHAQARNttbE60xkzhz60xD5Dwsmq4PnZ4a" +
            "E02j1CQrAe0+javMci6roY5z2GowHXDpFLKqopGyrkhaMjkysgttejmrMdh6ihfZxwyQw42HhdLrajcwDVhvBtiEyshBU+tmy9uh" +
            "4ZZtTh0MQzMOLR9HlwjdPyXGvlWRHC3o+kNDmGMA//0YxFNopAkmiqqjENeNc8ttMNtteh0QRMzzfEr2WciMqQSRw7E0KO2j7ClS" +
            "AD1RW9Fab0eCKXNs+0cBABKpDDhdbbUgRVEnpyRMWk6FcqNHq+PaKpHhaCCDbV/wK+cbPVmP0gmQlTiD1cXQt3RpSnt7RLYaRESW" +
            "6Qv7i4KdmR9vuPE0mI2YenB6OBGqKTuOaKvAAP/9GMRTaKQJJoqqoxDjXjPLbTDbbXC2iTAqBvFIwGXWJ1pgunD+OTEPkPCyafY+" +
            "fw3Qmm0eoSGVD2+D2rzHIuq6GOc/V0YDrh0illVUUxubkhaMjkysgtvcVNWY7D1FC+zjRwEAE7CQw42HhdLo8jdEcrDeDbEJlpCC" +
            "viSbL26HhliROH8GGZhxaPo8A0bvkxxr5AD//RjEU2ikCSaKqqMQ141zy20w221VkRwt6PvZUTDGHQ6IImZ5viV7LORGVIJI4dia" +
            "FHbR9hSpAB6oreitN6PBFMG2fdSGHC622pAiqJPTkiYtJ0K5UaPV8e0VSPC0EEG2r/gV842erMfrVMhKnEHq4uhbujSlPb2iWw0i" +
            "Ikt0hf3FwU7Mj7fceJpHAQAUTEbMPTgA//0YxFNosgkmuqqjEONc8ttMNttQ9HAkcFJxCqirwwtokwKgbMLWAy6xOtMF04c+tMQ+" +
            "Q8LJp9j52eGhNNo9QkKwHtPo2rzHIuq6GOc9hqMB1w6RSyqqKRsq5IWjI5MrILbXo5qzHYeooX2ccMkMONh4XS62o3MA1YbwbYhM" +
            "rIQVPrZsvboeGWbU4dDEMzDg//0YxFNosgkmqqqjENc8ttMNttS0fR5cI3T8lxr5VkRwt0cBABWj7w0OYYw6HRBEzPNbBHss5EZU" +
            "gkjhzxqKO2j7ClSAD1OmyitN6PBFLm2fETDDhdbbUgklEk9NImLSdCuT+D1Wc2iqR4WggmQ1fQwHzjZ6sx+tUyDtqIPVxdC3dGlK" +
            "WsyiWw0iIkt0hfYw4KdkAP/9GMRTaDIJJoVFTD9tWs29n9ZMcJtpNqNZZH2+wTzYzUYenB6OBHxKRCqirwwtpItogmFrAZdYnWuN" +
            "GdPqjEPkPCwKrg+zw0JpRwEANnEA////////////////////////////////////////////////////////////////////////" +
            "/////////////////////////////////////////////////////////////////////////////7R6iRVgPPo2rzHIurKGOew1" +
            "GA64dIk5VVEbKuSFoyOSK2Plsa1rW7D1FFsfLY1rWtHhcjLY+WxrWta65RJDrWGMFEzYAABHQBEQAELwJQABwQAA/wH/AAH8gBRI" +
            "EgEGRkZtcGVnCVNlcnZpY2UwMXd8Q8r/////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "/////////////////////0dAABAAALANAAHBAAAAAfAAKrEEsv//////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////R1AAEAACsBIAAcEAAOEA8AAD4QDw" +
            "ANeGRFz/////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "//////////////////////9HQQAwB1AAAHsMfgAAAAHABaiAgAUhAAfYYf/9GMRTaDIJJLD/07czElV793MtYM4tIM5NYtHveti2" +
            "Plsa1rWvdFbG9fLY1rWtRyqtWo1Y+pYSVCD6HR18tjWta23WgaprahRAs661MlyhX0MsaTOmMW8o0PXHcQcbrYsAoCfRACLcwAEF" +
            "gO2tb1iVZcQQExF1m3jZpjEoACjMzyy0wbZogHsxghTJ2YLOQP/9GMRTaKQJJqqirIxXXbPPfUcBABE3z10AYA+ClXZdGnY2BhAU" +
            "2wnNbzPLbZKYtrmszJdh3TqIxFBc/a6eIfDLXEMj8T5SI/ZBJeAzljYcUtn0QgdZGcYBtQ5DXD3a1oyjmWNXKu71R72SAzFga9Vc" +
            "iWS64DCFKC0ysQWrW2AU1lu4HddrxDrRRiNcXHwIiWinQAD//RjEU2iyCSaqrqyMV12zz02z10KIZRTgmawICtjcgz2sk79iSNYP" +
            "VijOEJWJCrqR7HOGMrPWYlHFRwEAEmwtoNGkFDD25JCOWgjEwDAapsMlnBW1rhALLlCpITmzRM6MUbyjQ8C5DjjjcRRAFAUNkUgi" +
            "3MBkHYDtwlN6xKsuOUaYi65g3jZpjE4xijMz1M4pg2zQ//0YxFNosgkmqqqsjFdds89M9dCjTZjBJGMTZgs5AYA+ClXZPhYMbAwg" +
            "KbYTmsSJa22SmLa5rMyOlBqdRGIoLn7XTMAcMtcQyPxPlIi3JCS8BnLGw4pbLI0gdZGcYBtQ5DBHAQATeG7WtGUcyxq5VOjVHvZI" +
            "DMWBr1U4xsl1wGEKUFplRqBrW2AU1lu4HdFdmh1oAP/9GMRTaLIJJqaqrIxXfXbPPTPXQoxGuLlIC7Emp0CiGUU4DmsCArY3IM9r" +
            "JOiYkjWD1YozhCVgoq6kexzhjKz1mDBxWwtoNGkFDD20JCOWgjEwDAapsIlnBc1rhALLlCioTmxpM6MUbyjQ8C5DiDjcRRAFAUNk" +
            "Ugi3MBkHYDtwlN6xKsuOUaYi60cBABSYN42aYxD//RjEU2iiCSaioqyMV4142zz030z10OMYozM8T1TBtmlGmzGCFMk2YLOQGAPg" +
            "pUmXSwY2BhAU2wmlbyWttkpi2uazMl2F06iMRQXP2uniHDLXEMj8T5SI/SEl4DOWNhxS2fNIHWRnGAbUNA1w3a1oyjmWNWiu7VHv" +
            "ZIDMWBqNVyNkuuAwhSgsarEBrW2AAAD//RjEU2iiCSagoqyMV141626zz303z10AU1lu4HjdtEOtRwEAFRRiNcXHwIhKKdAohlFO" +
            "CZsUBWxuQZ7WSd+981g9WKM4QlYKK+I9jnDGVnrMGDxMLaDRpBQw9tCWctBGJgGA1TYROwXNa4QCy5QqTN1miZ0Yo3lGh4G64443" +
            "EUQBQFDZhBFuYDIOwHbhTfMSrLgA//0YxFNoogkmoKKsjFeNeNuts89N9M9dDlGmIus4PmzTGJxjFGZnieqYNs0o02YwQpkmzBZy" +
            "AwB8FKky6WDGwMICm2E5reTltslHAQAWTFtc1mZbsLp1EYiguftdPEOGWuIZH4nykR+kJLwGcsbDiGs+aQOsjOMA2oaBrhu1rRlH" +
            "MsatFd2qPeyQGYsDUarkbJdcAP/9GMRTaKIJJqiirIxXXrbrPPfTfPXQBhClBaZOIFWtsAprLdwPG7aIdaKMRri4+BEJRToFEMop" +
            "wTNigK2NyDPayTv2PmsHqxRnCErEhXxHsc4Yys9ZiUeJhbQaNIKGHtySzloIxMAwGqbDD2CtrXCAWUcBADcJAP//////////coVJ" +
            "m6zRM6MUbyjQ8DdcccbiKIAoChswgi3MAAAA//0YxFNopAkmqqKsjFdds89N9M9dBkHYDtwlPqqVZcco0xF1zB8/mmMTjGKMzPU9" +
            "TUG2aUabMYJIyTXYLOQGAPgpV2XRp2NgYQFNsJzW8zy22SmLa5rMyXYd06iMRQXP2uniHwy1xDI/E+UiP2QSXgM5Y2HFLZ9EIHWR" +
            "nGAbUOQ1w92taMo5ljVyru9Ue9gAR0AAEQAAsA0AAcEAAAAB8AAqsQSy////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "//////////////////////////////////////////////////////////////////////////////9HUAARAAKwEgABwQAA4QDw" +
            "AAPhAPAA14ZEXP//////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "/////////////////////////////0dBADgHUAAAulR+AAAAAcAFqICABSEACdWB//0YxFNopAkmqqKsjFdds899N89dEgMxYGvV" +
            "XIlkuuAwhSgtMrEFq1tgFNZbuB3Xa8Q60UYjXFx8CIlop0CiGUU4JmxQBWxuQZ7WSd+x9cYPVijOEJWJCvkr2OcMZWesxKPE3LaD" +
            "RpBQw9uSWbjQRiYBgNU2GTsbW1rhALLlCpIXXmiZ0Yo3lGh4G6/OONwA//0YxFNosgkmqqqsjFdds89MRwEAGfXQRRAFAUNkUgi3" +
            "MBkHYDtwlN6xKsuOUaYi65g3jZpjE4xijMz1M4pg2zSjTZjBJGMTZgs5AYA+ClXZPhYMbAwgKbYTmsSJa22SmLa5rMyOlBqdRGIo" +
            "Ln7XTMAcMtcQyPxPlIi3JCS8BnLGw4pbLI0gdZGcYBtQ5DB4bta0AP/9GMRTaLIJJqqqrIxXXbPPTPXQZRzLGrlU6NUe9kgMxYGv" +
            "VTjGyXXAYQpQWmVGoGtbYBTWW7gd0V1HAQAamh1ooxGuLj4C7Emp0CiGUU4JmsCArY3IM9rJO/YkjWD1YozhCViQq6kexzhjKz1m" +
            "JRxWwtoNGkNDD25JCOWg1EwCAapr4M6Bu1rhAJLlCpczm1pMuAD//RjEU2iyCSaqqqyMV220z0002MUjyjQjBDTSDdEZRgFASZtq" +
            "Ai3MBkJYDtxlwcxKs5IcaYi6ge3pFJdFAxijM0FVhAa2xCjTZjBKcMk1gc6CUA+Ck5JPhXMbAggKbYT6s0cBABurHNtkhi2uazIT" +
            "uNamGiDKC5+wmVkHDLWGMj8T5lOuCQkvYhDxsOKWa3NIGOgA//0YxFNosgkmqqqsjFdttM9NNNhoGAbUTCQeBrWtGUcyxrSnYzFE" +
            "vhISsWBqR04wgl1wEEKUFvkxqmDW2AQ1lu4CRQzWhvopBmuLlJK/kmprijGUU4B7MoArYuIQlrJPAGvzWD1o40BCVgZy6hYxrhjK" +
            "z1mJhxokjYTGkNDD26jCVrAjEoCAapr0RwEAHDZwbNa4AP/9GMRTaLIJJqqqrIxXbbTPTTTYQCS5QozNmtaSGjFI8o0IwQ00g3RG" +
            "UYBQEmbagItzAZCWA7cZcHMSrOSHGmIuoHt6RSXRQMYozNBVYQGtsQo02YwSnDJNYHOglAPgpOST4VzGwIICm2E+rOrHNtkhi2ua" +
            "zITuNamGiDKC5+wmVkHDLWGMj8T5lOuCQkvYAP/9GMRTaKQJJqqqLIxXbbTPTTTfTYhDxsOKWb98QMdDQMBHAQAdNqJhLAFrWtGU" +
            "cyxrSn3eqJfCQlYsDUjusSCXXAQQpQW+TjPQbmwCGst3ASPj5odaKQZri5STESzU5xRjKKcA9pRorYuIQlrJPAHDfMHrRxoCErAz" +
            "oYdjGuGMrPWYmHibkbCY0hoYe3UbNywIxAD//RjEU2ikCSaqqiyMV220z003032KAgGqa9D8N2bZwgElyhRmfb1pNaMUjyjQjBef" +
            "EHGIyjAKAkzfQaLcwGQlgO3GXXepVnJDjUcBAB4xF1A+ulUl0UDGKMzQVdTLW2IUabMYJTiTXYHOglAPgpOSexrmOgQQFNsJ9Xu4" +
            "c3WSGLa5rMhY3zU60QZQXP2Ezigwy1gA//0YxFNosgkmqqqsjFdttM9NNNhjI/E+ZTrgkJL2IQ8bDilmtzSBjoaBgG1EwkHga1rR" +
            "lHMsa0p2MxRL4SErFgakdOMIJdcBBClBb5Mapg1tgENZbuAkUM1ob6KQZri5SSv5Jqa4oxlFOAezKAK2LiEJRwEAPwkA////////" +
            "//9rJPAGvzWD1o40BCVgZy6hYxrhjKz1mJhxokjYTAD//RjEU2iyCSaqqqyMV220z0002GkNDD26jCVrAjEoCAapr0NnBs1rhAJL" +
            "lCjM2a1pIaMUjyjQjBDTSDdEZRgFASZtqAi3MBkJYDtxlwcxKs5IcaYi6ge3pFJdFAxijM0FVhAa2xCjTZjBKcMk1gc6CUA+Ck5J" +
            "PhXMbAggKbYT6s6sc22SGLa5rMhO41qYaABHQBERAELwJQABwQAA/wH/AAH8gBRIEgEGRkZtcGVnCVNlcnZpY2UwMXd8Q8r/////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "/////////////////////////////////////////////////////////////////////////////////////0dAABIAALANAAHB" +
            "AAAAAfAAKrEEsv//////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////R1AAEgACsBIAAcEAAOEA8AAD4QDwANeGRFz/////////////////////////////" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "//////////////////////////////////////////////////////////////////////////////////////9HQQAwB1AAAPmc" +
            "fgAAAAHABIiAgAUhAAvSof/9GMRTaLIJJqqqrIxXbbTPTTTYgygufsJlZBwy1hjI/E+ZTrgkJL2IQ8bDilmtzSBjoaBgG1EwkHga" +
            "1rRlHMsa0p2MxRL4SErFgakdOMIJdcBBClBb5Mapg1tgENZbuAkUM1ob6KQZri5SSv5Jqa4oxlFOAezKAK2LiEJayTwBr81g9aON" +
            "AQlYGcuoWMa4AP/9GMRTaLIJJqqqrIxXbbTPTUcBABE02GMrPWYmHGiSNhMaQ0MPbqMJWsCMSgIBqmvQ2cGzWuEAkuUKMzZrWkho" +
            "xSPKNCMENNIN0RlGAUBJm2oCLcwGQlgO3GXBzEqzkhxpiLqB7ekUl0UDGKMzQVWEBrbEKNNmMEpwyTWBzoJQD4KTkk+FcxsCCApt" +
            "hPqzqxzbZAD//RjEU2iyCSaqqqyMV220z0002IYtrmsyE7jWphogygufsJlZBwy1hjI/E+ZTrgkJL2IQ8bDilmtzRwEAEkgY6GgY" +
            "BtRMJB4Gta0ZRzLGtKdjMUS+EhKxYGpHTjCCXXAQQpQW+TGqYNbYBDWW7gJFDNaG+ikGa4uUkr+SamuKMZRTgHsygCti4hCWsk8A" +
            "a/NYPWgA//0YxFNosgkmqqqsjFdttM9NNNjjQEJWBnLqFjGuGMrPWYmHGiSNhMaQ0MPbqMJWsCMSgIBqmvQ2cGzWuEAkuUKMzZrW" +
            "khoxSPKNCMENNIN0RlGAUBJm2oCLcwGQlgO3GXBHAQATcxKs5IcaYi6ge3pFJdFAxijM0FVhAa2xCjTZjBKcMk1gc6CUA+Ck5JPh" +
            "XMbAAP/9GMRTaLIJJqqqrIxXbbTPTTTYggKbYT6s6sc22SGLa5rMhO41qYaIMoLn7CZWQcMtYYyPxPmU64JCS9iEPGw4pZrc0gY6" +
            "GgYBtRMJB4Gta0ZRzLGtKdjMUS+EhKxYGpHTjCCXXAQQpQW+TGqYNbYBDWW7gJFDNaG+ikGa4uUkr+SamuKMZRTgHkcBABTMoArY" +
            "uAD//RjEU2ikCSaqqiyMV2200000301IQlrJPAHDuMHrJxoCErAzoYdjGuGMrPWYmHibkbCw0hoYe3UbNywIxKAgGqa9D8A2bZwg" +
            "ElyhRmfb1pNRMUjyjQjBefNHHQykAKAhrMQHDMnGQtgO3GFXeqTqxCiTEXXz64xSW3OMYozNBV1MtdlpSJsxgkeIlx4c5AD//RjE" +
            "U2iyCSaqquyMV220011301GYA+ClRHFZGsdAgQKbRwEAFWE9rOqXNzkhyWuazJzttqDUCDKC5+wkzmGabXIMj8T5kOtySh0wpCxs" +
            "OL6S7tIF0RHGAbUTSQgBsLOGUkyxq0m6bJkvZIzMWBp9c4tal1wECKUFukxoCDbWAQ9lu4CjPrVBdchBmuLlIMQkKB0A//0YxFNo" +
            "NAklpUVyTMU2X0c0h21j1g0k1iKQZRTOCYEzEmlkKS1kngOe+YOOSiOEJ+jF+BMq2AxlZ6chsaNyti0iR0MZiCD7rgRHAQA2cQD/" +
            "////////////////////////////////////////////////////////////////////////////////////////////////////" +
            "////////////////////////////////////////////////YmAQDVXU2Kas1rggJLkVjJ8ekJGJyEeUZ0cNP4Ahd73gE2T5bHzW" +
            "ta977Adt8tj5rWte+CYi6+Wx81rWtsJRAl1hivUTNg==",
        )
    }

    /** Where the second recording starts in [TWO_RECORDINGS]. */
    const val SECOND_STARTS: Long = 5828L
}

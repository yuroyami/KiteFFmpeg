package io.github.yuroyami.kiteffmpeg

/** A raw H.264 stream whose pictures carry user data (#568), and two recordings in one transport stream (#583). */
internal object FrameDataFixtures {
    /**
     * Four pictures of a moving test pattern from x264. The first carries two user data messages, x264's own and
     * [MESSAGE], which FFmpeg's `h264_metadata` put there.
     */
    val H264_WITH_USER_DATA: ByteArray by lazy {
        decodeBase64(
            "AAAAAWdkAAqstCE2AiAAAAMAIAAABkHiRNQAAAABaO8PywAAAQYF//9q3EXpvebZSLeWLNgg2SPu73gyNjQgLSBjb3JlIDE2NCBy" +
            "MzEwOCAzMWUxOWY5IC0gSC4yNjQvTVBFRy00IEFWQyBjb2RlYyAtIENvcHlsZWZ0IDIwMDMtMjAyMyAtIGh0dHA6Ly93d3cudmlk" +
            "ZW9sYW4ub3JnL3gyNjQuaHRtbCAtIG9wdGlvbnM6IGNhYmFjPTEgcmVmPTEgZGVibG9jaz0xOjA6MCBhbmFseXNlPTB4MzoweDEx" +
            "MyBtZT1oZXggc3VibWU9MiBwc3k9MSBwc3lfcmQ9MS4wMDowLjAwIG1peGVkX3JlZj0wIG1lX3JhbmdlPTE2IGNocm9tYV9tZT0x" +
            "IHRyZWxsaXM9MCA4eDhkY3Q9MSBjcW09MCBkZWFkem9uZT0yMSwxMSBmYXN0X3Bza2lwPTEgY2hyb21hX3FwX29mZnNldD0wIHRo" +
            "cmVhZHM9MiBsb29rYWhlYWRfdGhyZWFkcz0xIHNsaWNlZF90aHJlYWRzPTAgbnI9MCBkZWNpbWF0ZT0xIGludGVybGFjZWQ9MCBi" +
            "bHVyYXlfY29tcGF0PTAgY29uc3RyYWluZWRfaW50cmE9MCBiZnJhbWVzPTAgd2VpZ2h0cD0xIGtleWludD0yNSBrZXlpbnRfbWlu" +
            "PTIgc2NlbmVjdXQ9NDAgaW50cmFfcmVmcmVzaD0wIHJjX2xvb2thaGVhZD0xMCByYz1jcmYgbWJ0cmVlPTEgY3JmPTIzLjAgcWNv" +
            "bXA9MC42MCBxcG1pbj0wIHFwbWF4PTY5IHFwc3RlcD00IGlwX3JhdGlvPTEuNDAgYXE9MToxLjAwAAUiCG82k7ezTyyWUyFJL+7l" +
            "uGRyb25lIDUyLjVOIDEzLjRFAIAAAAFliIQd/9Ks/dCb2bbm2b7+cG0Ux8eHorqha1lU5EWEgnZwVhTiwASs1ZLKTS2w+AoN59Hk" +
            "TS7J620cKpYj00VNNpe+IEVtVWdB7Zog2yCWCKeqBpHSgab9R0a1dN94yNPo+J44f+k+uOYTNExfsS7G0zS5gSd7EFEUDHZgf+le" +
            "gscN7CugA2MrUtXAvOW5VdJSMLBtsEQnPqLdddFm1FuwReEIe/PNjfDfE3+EfUkRvrqPHbxqN1XNsXow8CZr/1/TkJDOgRbxmAkp" +
            "xrZJyp8G34dpWoOza4FIorxG6wJJIx/efScyrIj+lSRFSqH2H4AvTIiCfbZz8A2rjD4beO8NWKkmzeMBI5e5kjYCatuEkkte+VwO" +
            "H+B3006kdU9/GMEkOBSvLX5JedOQe0XLzfLCuLbH/6sCJwCLJvJK1YdC5WNxiYv6Q/RuO/5qvl1TKpzaVTbPJkNlmPw/nojwbE7y" +
            "+6fKz9Dbe1O7/q7JQN+0SQ+kn/n98JRHtNyD8wM/Vehm6RPX55xYQART6+3eWxkZ/vTZYAr/oC9rg4hszy4zqjl8uqi/uGWJaN+c" +
            "//34dQymlTFianIcXgwaoBzyx5CTrE3cKLpBb53Cqgx7bbW1MA/vFmg5J9XREbGHbe85QY29KeC7dqGX7Mf09VhJkZufQ1fpMY5O" +
            "PZM9RT/rJkJQJUFI0z+KSKuakZ9ghbJEqeDYyLxLB00/Sj0Um+c1eHDlGz7yub388Bnp833H4bymUF1VL0eLRE5CpErFNLJ6fJAr" +
            "8MeEMdAwkgQ/uhT7jbTFEMzCBJ9qyaWhcwDqAj7LiQ+ylhsbpPI3qj/iF97wVpRiXw/Oc/uY5nN5Jp8Szap5Po+4tJ7udbksjycM" +
            "vfQTYyEzvRThr7h4r/UcZZG+K71/E1rj0zplbPtQ6y/LMSzGV2M9STjLXyvlMjC8grVP9Bhua14RU5OvVeAkMoGUJIE4clAPvK8O" +
            "9xBsCgY6NbE7Bi4CDhSqR795hySAjWIOI/otLby08aDk+nECDek1knL5A6gFdV2vFXrsObt9wHhZFsIPgKWvo+l0Mh3aH+ckmYxt" +
            "ldI7bvZcL+96CTp6ZgIgrazi0yPiSnJFJ8s6EiGDGE/3J/8qAERXV2DA1FYs3W/zcO4igyq9GDSMQ1QJJG5fsfnKyfgWZ1hKSRuW" +
            "TubTkEg/tyIfvdPATh0tCgZQShDdvErnhg3GbFK16W576xLmUPyEz5ZkaafD+1LmPlWc+wEH8tDfJzNMape4lRw8CaLeur9oYc/Y" +
            "keDbUMWCVdXpSCuAZor3KfdJpqLM7cpwGPD05xQCPh6efU5cI8x1+Y7DA86oY91PBEeuMai3USDTRvy2yG1V8QAAAAFBmiYhD5R7" +
            "C+0O3kMlS8gZLc1VGov/ev/UGPxzcQYshGIrHs1eaDj2+jqYC8oK3+gwJW95GWfVvvZRFQgRAiej+QPyNjbBb5fm9Ceh3AHqJUKW" +
            "6eS6dOlyl293XmyEUKpLAC+dBMQQkP3Ku8gqY/qUfqs5z5HGfwR1tFVJpxDoiVzgpB+XHYGBgsEeMT8IWk4mPxFdsfyje/Shhra/" +
            "Jup6Dyt4NST/iwZ3QPdtuwSgZ2YgrpbrUGLs54AAAAABQZpGIS/Rr/aGFdMfAkTb78yKwUPTY3ryBnUUhFWV4lmwSmkpIGuMcycJ" +
            "cnjN1yR/p3VomFQdN5CxtOqSyNj97t443fAnbZX/4b//6yW1PrlNMDMJumnMs/4WAqLJndzOSXf6K87ZIyUTvfFSL8PmFJ/3DvaD" +
            "w5RxCfjTZPip6jKWHN10zR/+ZIJtca77b/frKg3vMYbIFK7jjVplTby99Ti7/rhnjpx/7ItVRa6pAFWuwkHNYYdYjqbMK1/8VfSX" +
            "2vv/kpIZAAAAAUGaZiFv1VnWJPTNqEnry2///CjUBPfptMnf6V4fydNfWBtb2H05mH67wYvlhOGRUmV4yEpomf24aVg7OTaYXsL+" +
            "yiYFIJ5AoNEklYRywUrvenc69v2V5yTBmrR8vij0tC/+kEG00lDSaqbs4HBKsgtYtU9Qth++w5fIX6CnBiY+KUM8GHhFx6cxkNmR" +
            "ny6jVT9h/1BUH/E8nszxmhwk62f64Ri7krHjdyvo0fAaGUxLiA==",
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

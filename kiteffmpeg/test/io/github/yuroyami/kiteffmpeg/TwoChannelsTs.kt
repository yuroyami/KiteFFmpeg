package io.github.yuroyami.kiteffmpeg

/** One transport stream with two channels, each a picture and a sound. ProgramContractTest has its command. */
internal object TwoChannelsTs {
    const val sha256: String = "bef9a92a5391c7c7e26cc67f08daf8c339499f85d0cd6cfed302f70d4d407fa6"

    val bytes: ByteArray by lazy {
        decodeBase64(DATA.filterNot { it.isWhitespace() }).also { decoded ->
            check(decoded.size == 3196) { "TwoChannelsTs fixture size changed: ${decoded.size}" }
            check(sha256Hex(decoded) == sha256) { "TwoChannelsTs fixture digest changed" }
        }
    }

    private val DATA: String = """
R0AREABC8DwAAcEAAP8B/wAB/IATSBEBBkZGbXBlZwhDaGFubmVsQQAC/IATSBEBBkZGbXBlZwhDaGFubmVsQqNEBoP/////////
////////////////////////////////////////////////////////////////////////////////////////////////////
//////////////////////////////////////////////////9HQAAQAACwEQABwQAAAAHwAAAC8AEggnpN////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
/0dQABAAArAdAAHBAADhAPAAAuEA8AAD4QHwBgoEZnJhAIDuTBz/////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////R1ABEAACsB0AAsEAAOEC8AAC4QLwAAPhA/AGCgRlbmcAkYo9
Hf//////////////////////////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
//9HQQAwB1AAAHzPfgAAAAHgAACAgAUhAAffbQAAAbMBABAT///gGAAAAbUUigABAAAAAAG4AAgAQAAAAQAAD//4AAABtY//80GA
AAABARPzqABuAXAgfjggfhgDEB0AnANCYAxAMAC4BOQwB8gB0AagOiEGoSTQDRBDAdAMQ0sMTyGUXkgOwEw0hfrwYgrjEJ6b1oIA
GIIAFRNBA+pADABCAYAD0A1AYgOwB+TQHRDADQA1ATgIQKp5QCcoAEcBABH8NIQBWGl4B2lIFEhoFCEUQwFBZeIW+DGS3uaAOAGI
AvBAApBA/KAE4aCCA6APwEKQDUAfgF4A/JgYA2AqQunAIQKgMQK8MKBCAIDeWA2QAxzl7L2yRmG1YIAJwA7AFgIAHgAwAMgB2QwB
iAPAHeJo0lhgaAxAdAJgGz8hoCS0k0mnJIYxaMtDGyAMOWAFhYASlABW6eAP0ACoEEBx8ACXExG4BeNJXAdAB+gAuxfSBQAn5CAb
9GJPRwEAMn4A////////////////////////////////////////////////////////////////////////////////////////
//////////////////////////////////////////////////////////////////////////////8pUgE6EgUAFAA5AFoA4GoA
LibgBtwGBYDAbyaViWAJOAL2AYFOAnISA0soAYgB24YjBvJpD3cAtCZHQAARAACwEQABwQAAAAHwAAAC8AEggnpN////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
/////0dQABEAArAdAAHBAADhAPAAAuEA8AAD4QHwBgoEZnJhAIDuTBz/////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////////R1ABEQACsB0AAsEAAOEC8AAC4QLwAAPhA/AGCgRlbmcA
kYo9Hf//////////////////////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
//////9HQQIwB1AAAHzPfgAAAAHgAACAgAUhAAffbQAAAbMBABAT///gGAAAAbUUigABAAAAAAG4AAgAQAAAAQAAD//4AAABtY//
80GAAAABARP5wTEAC4A0AHQFAE4BfhnJobiEhgCssNJpNLJqSgwmEwhEIaGhob2UgMK6W37Nv60AIwQQKwBKANEE0BOCF/yBTAO0
gIAMAhf5kwCuAT4mhm4DDgMCiUAnwFRqNwG3DCWMw1hi7qgBiTCaUQgAoEcBAhEDXFgB8QgKAg/2EwNAQ9GLKATBoCdAGAKBoajq
JQGVDUsGbti059bwC8BgAapAClIAjADsDIBdxgBgCD/IAWFYChYCEoAdIAQJAT4hOMAKgA5UBnAhAFDQjBrQAOgQATQBMAaAUAQc
h8CgaBUChCAqkArADwmBnIZDAYJxMwDpABQQ/gHYDvYDO+JpYaxxMLPvcAFQAlIeAdAD4B2TAHQYBQAtJoA4IeOGhnRyYBUoA15Y
GSF+ghENRwECMq4A////////////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
//////////////////////////////////////////////9ZPxSMWhwC1HhHQQEwAUAAAAHAASiAgAUhAAfYYf/9FMRTZCIs/MVl
cv4dxh1l0e962LY18173t6tjXzXs6nlpKkVqCa2rs183hDkouC+BPOAny2FusxkMTLYS6pnky2thEzR7rJYrMlABLr1NkziEpvIG
nc4hIAsOhuqlDP/9FMRTaCIqqMl4y000JYejycsK8sR3R6IsM1YDrNGMuAh40yD2RuhL2NSQhG6jBXb5mnWsEErypue3uqYHQ1sJ
MvNuB4aBg0cBATE/AP//////////////////////////////////////////////////////////////////////////////////
WKTxyErWAPE3sgMcVyZ+mnBw6EqqS0AA//0UxENkIgAAtf5Rz5yP52n6Gz6W35dZbFsa+aV2ti2NfNFtRtbGvmqjs2A0GhQZkpPy
6NLu62LY1813dbFsa+a7uti2NfNd3WxbGvmu7rYtjXzXd1sWxr5ru62LY180R0EDMAFAAAABwAEogIAFIQAH2GH//RTEU2QiKD0T
GLOGs9ns4s3veti2NfNe6C2LY180/J1PaS49aH0mS7NfNJdohLgKQVlyNMtjX6sohS62KuqobS9LY2wwtHiUmr5I05IrypDhuwtt
HpiuIqxdOGcrK7D//RTEU2giK6kjOttdMyzmJKiqboy8EitVJeocNVR64moitB3BbK0rjEPsJCuH7wx9IZhlo+LawPH7YDbquCzK
jaubrVsyTKRHAQMxPwD/////////////////////////////////////////////////////////////////////////////////
/08hjFwxBpEMfNlQkfoUgkq6O9Oje+7MAP/9FMRDZCIAAPX+MY+Ye+al+ep+iq+daOpbGvmpSh0tjXzXlHuWxr5ug7WAM9qUIZIE
FujS7uti2NfNd3WxbGvmu7rYtjXzXd1sWxr5ru62LY1813dbFsa+a7uti2NfNA==
"""
}

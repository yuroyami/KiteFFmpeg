package io.github.yuroyami.kiteffmpeg

/** Short sounds that state their loudness (#515). */
internal object ReplayGainContractMedia {
    /** An MP3 whose LAME header has a track gain and no peak. `ffprobe` prints a gain of -4.4 dB and a peak of unknown. */
    val mp3: ByteArray by lazy {
        decodeBase64(
            "//tAwAAAAAAAAAAAAAAAAAAAAAAASW5mbwAAAA8AAAAFAAACwABoaGhoaGhoaGhoaGhoaGhoaGhojo6Ojo6Ojo6Ojo6Ojo6Ojo6Ojo60tLS0tLS0tLS0" +
            "tLS0tLS0tLS0tNra2tra2tra2tra2tra2tra2tra//////////////////////////8AAAAATGF2ZiBsYW1lAAAAAAAALiwAAAAAJAMGAAAAAAAAAsA9" +
            "ZPvOAAAAAAD/+xDEAAAEdBNVVJCAMKYJrzcaIAIAAa05QAABWTo9UFAIBgkB8HwfB8oCAIBhEHwf1Ag7E4f4g3AEk/bAYDgcDgAAAAAAKIkqmRRkCOkC" +
            "SBaj94UB8BMb8CKUL6gaEvwkDSoKABgwAP/7EsQCg8VYHSAd4AAomwPjQa9oTMwJALxABIYA4Hhn7vamYwOWYcQRJgwAfmBCBgYFIExgXgPFmrSVh5gg" +
            "hmT5xLRhfiimq9Sian4ophhAzHPemfSmaPGbjmJCuJTgm76qMNDjDh0x0//7EMQDg8UEHxgN+yJArYRigb9sSIM+gzCvG+NQzhw06xtDCeBtNcwCBm6o" +
            "dX5rBsmloc/X9CRBiYiZscG7xpiXDtHBX1wb/A7hiahPnCMhniMZmfmZPBiwsweMU+Af+r6KMKETDxwx//sSxAMDxQAfGA37IkC0BCQCvAAFo7M9hjCm" +
            "HJNNvms0uBvzCXBwNJEBBG8mdvhrhM1ng3+v6HZEIApgPgLmAsC4YMQbRpRMKmgSPeYgIVZg+gXmAqCCYHIGJgagYg0AGL28FI0BIgEC//sQxAKABPw7" +
            "SBmjgACQhaDDnmAAGC8LCjIInhXB8mWsMWMlNv3IilnHB2N5vJkAREWZhUFfljwswAOAFQxjtE1PET4BaLyT4TYyn6dQ1W6kiAQkJA1Bo99Z3iJMQU1F" +
            "My4xMDCqqqo=",
        )
    }

    /** A FLAC file with the four tags: -7.25 dB, 0.98765, +1.5 dB and 1.0. */
    val flac: ByteArray by lazy {
        decodeBase64(
            "ZkxhQwAAACICQAJAAAAMAAAMAfQA8AAAAKAE28ZtjkVZdpuzipLNb32dhAAAjwYAAABmZm1wZWcEAAAAHgAAAFJFUExBWUdBSU5fVFJBQ0tfR0FJTj0t" +
            "Ny4yNSBkQh0AAABSRVBMQVlHQUlOX1RSQUNLX1BFQUs9MC45ODc2NR0AAABSRVBMQVlHQUlOX0FMQlVNX0dBSU49KzEuNSBkQhkAAABSRVBMQVlHQUlO" +
            "X0FMQlVNX1BFQUs9MS4w//hkCACfNwAAAEEt",
        )
    }
}

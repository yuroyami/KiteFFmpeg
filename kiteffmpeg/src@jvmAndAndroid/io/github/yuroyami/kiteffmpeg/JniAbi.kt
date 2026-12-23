package io.github.yuroyami.kiteffmpeg

/**
 * The version of the C surface that this Kotlin code calls, `KITECODEC_C_ABI_MAJOR` and
 * `KITECODEC_C_ABI_MINOR` of `kitecodec_abi.h`. Move them with those two.
 *
 * A packager can supply its own JNI library, so the library and this code can come from different
 * releases (#385). The first call refuses a library that [abiRefusal] refuses.
 */
internal const val JNI_ABI_MAJOR: Int = 6
internal const val JNI_ABI_MINOR: Int = 17

/**
 * Why a library whose `kc_abi_version()` is [packed] cannot serve this code, or null when it can. A
 * library of the same major version and a newer minor version only adds what this code does not call.
 */
internal fun abiRefusal(packed: Int): String? {
    val major = packed ushr 16 and 0xFF
    val minor = packed ushr 8 and 0xFF
    if (major == JNI_ABI_MAJOR && minor >= JNI_ABI_MINOR) return null
    return "this JNI library holds C ABI $major.$minor, and this KiteFFmpeg needs C ABI " +
        "$JNI_ABI_MAJOR.$JNI_ABI_MINOR. Use the library of the same release."
}

/**
 * Runs [load], and names the likely reasons when the JNI library asks for a method or a class that
 * this code does not have. The library registers every method while it loads, before [abiRefusal] can run.
 */
internal inline fun loadRegistered(load: () -> Unit) {
    try {
        load()
    } catch (missing: LinkageError) {
        // NoSuchMethodError for a method, and NoClassDefFoundError for a class that a shrinker renamed.
        if (missing is UnsatisfiedLinkError) throw missing
        throw UnsatisfiedLinkError(
            "the JNI library of KiteFFmpeg does not match this KiteFFmpeg: $missing. Either the library " +
                "is from another release, and you need the one of the same release, or a shrinker such as " +
                "ProGuard removed or renamed it, and you need the keep rules of META-INF/proguard/kiteffmpeg.pro.",
        ).apply { initCause(missing) }
    }
}

package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The keep rules cover every name that the native library needs, so a shrunk app still loads it (#377). */
class JniKeepRulesTest {

    private val repoRoot = File(checkNotNull(System.getProperty("kiteffmpeg.repo.root"))).canonicalFile

    private val manifest = """KJ_METHOD("io/github/yuroyami/kiteffmpeg/Internals", "nativeInit", "()I", kj_abi_init)"""
    private val c = """
        #define KJ_EXCEPTION "io/github/yuroyami/kiteffmpeg/JniHandleException"
        /* GetMethodID(env, cls, "gone", "()V") */
        st->read = (*env)->GetMethodID(env, cb_class, "read", "([BI)I");
        os->open = (*env)->GetMethodID(env, opener_class, "open",
                                       "(Ljava/lang/String;)Lio/github/yuroyami/kiteffmpeg/JniByteIo;");
    """
    private val rules = """
        # -keep class io.github.yuroyami.kiteffmpeg.Commented { void out(); }
        -keep class io.github.yuroyami.kiteffmpeg.Internals {
            native <methods>;
        }
        -keep class io.github.yuroyami.kiteffmpeg.JniHandleException {
            <init>(java.lang.String);
        }
        -keep class io.github.yuroyami.kiteffmpeg.JniByteIo {
            private int read(byte[], int);
        }
        -keep class io.github.yuroyami.kiteffmpeg.JniByteOpener {
            io.github.yuroyami.kiteffmpeg.JniByteIo open(java.lang.String);
        }
    """

    @Test
    fun rulesThatCoverEveryNamePass() {
        assertEquals(emptyList(), JniKeepRules.missing(rules, manifest, listOf(c)))
    }

    @Test
    fun aNameWithoutARuleIsReported() {
        assertEquals(
            listOf("the native methods of io.github.yuroyami.kiteffmpeg.Internals"),
            JniKeepRules.missing(rules.replace("native <methods>;", ""), manifest, listOf(c)),
        )
        assertEquals(
            listOf("a method int read(byte[], int)"),
            JniKeepRules.missing(rules.replace("read(byte[], int)", "read(byte[], long)"), manifest, listOf(c)),
        )
        val renamed = JniKeepRules.missing(rules.replace("JniHandleException {", "Other {"), manifest, listOf(c))
        assertEquals(listOf("the class io.github.yuroyami.kiteffmpeg.JniHandleException"), renamed)
        val newLookup = """id = (*env)->GetStaticMethodID(env, klass, "later", "(J[Ljava/lang/String;)V");"""
        assertEquals(listOf("a method void later(long, java.lang.String[])"), JniKeepRules.missing(rules, manifest, listOf(c, newLookup)))
    }

    @Test
    fun theMetadataOfANativeImageFollowsTheRules() {
        val metadata = JniKeepRules.reachability(rules)
        assertEquals(4, metadata.split("\"jniAccessible\": true").size - 1)
        assertTrue("""{ "name": "<init>", "parameterTypes": ["java.lang.String"] }""" in metadata, metadata)
        assertTrue("""{ "name": "read", "parameterTypes": ["byte[]", "int"] }""" in metadata, metadata)
        assertTrue("Commented" !in metadata && "native <methods>" !in metadata, metadata)
    }

    @Test
    fun theRealRulesCoverTheRealLibrary() {
        JniKeepRules.check(repoRoot)
    }
}

package io.github.yuroyami.kiteffmpeg.buildtools

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ArchiveMembersTest {

    /**
     * FFmpeg, dav1d, LAME and libvpx once had no stack protector on three platforms, and the check of
     * the linked library passed, because libopus hardens itself (#314).
     */
    @Test
    fun `an archive with no hardened object is refused on every target that builds with the protector`() {
        val folder = Files.createTempDirectory("kiteffmpeg-hardening").toFile()
        try {
            val plain = folder.resolve("libplain.a").apply { writeText("!<arch>\nmemcpy") }
            val hardened = folder.resolve("libhard.a").apply { writeText("!<arch>\nmemcpy\u0000__stack_chk_fail") }
            TargetTriple.entries.forEach { target ->
                ArchiveMembers.requireStackProtector(hardened, target)
                if (target.hardeningFlags.isEmpty()) {
                    ArchiveMembers.requireStackProtector(plain, target)
                } else {
                    val failure = assertFailsWith<BuildFailure>(target.dirName) { ArchiveMembers.requireStackProtector(plain, target) }
                    assertEquals(true, failure.message?.startsWith("No object in libplain.a for ${target.dirName}"), failure.message)
                }
            }
            // Apple's clang adds it by itself, so there is no flag to lose.
            val apple = TargetTriple.entries.filter { it.isMobileApple } + TargetTriple.MacosArm64 + TargetTriple.MacosX64
            assertEquals(apple.toSet(), TargetTriple.entries.filter { it.hardeningFlags.isEmpty() }.toSet())
        } finally {
            folder.deleteRecursively()
        }
    }

    /** winpthreads can lose a wake-up, so a VP9 encode with two threads on Windows waited for ever (#219). */
    @Test
    fun `a Windows archive that calls a refused function is refused by the name of the object`() {
        val folder = Files.createTempDirectory("kiteffmpeg-coff").toFile()
        try {
            // Its own symbol, a name longer than 8 bytes that it needs, and a common one, whose value is its size.
            val own = coff(Symbol("pthread_x", section = 1), Symbol("memcpy", section = 0), Symbol("pthread_size", section = 0, value = 8))
            val calls = coff(Symbol("run", section = 1, auxiliary = 1), Symbol("pthread_cond_wait", section = 0))
            val clean = folder.resolve("libclean.a").apply { writeBytes(archive("own.o" to own)) }
            val old = folder.resolve("libold.a").apply { writeBytes(archive("own.o" to own, "thread.o" to calls)) }
            ArchiveMembers.refuseWindowsCalls(clean, "pthread_", "threads")
            val failure = assertFailsWith<BuildFailure> { ArchiveMembers.refuseWindowsCalls(old, "pthread_", "threads") }
            assertEquals("threads: pthread_cond_wait from thread.o in libold.a.", failure.message)
            val elf = folder.resolve("libelf.a").apply { writeBytes(archive("a.o" to ByteArray(64))) }
            assertFailsWith<BuildFailure> { ArchiveMembers.refuseWindowsCalls(elf, "pthread_", "threads") }
        } finally {
            folder.deleteRecursively()
        }
    }

    private class Symbol(val name: String, val section: Int, val value: Int = 0, val auxiliary: Int = 0)

    /** An x64 COFF object with no section and [symbols], each with its name in the string table. */
    private fun coff(vararg symbols: Symbol): ByteArray {
        val rows = symbols.sumOf { 1 + it.auxiliary }
        val buffer = ByteBuffer.allocate(20 + rows * 18 + 4 + symbols.sumOf { it.name.length + 1 }).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putShort(0x8664.toShort()).putShort(0).putInt(0).putInt(20).putInt(rows).putInt(0)
        var name = 4
        symbols.forEach { symbol ->
            buffer.putInt(0).putInt(name).putInt(symbol.value).putShort(symbol.section.toShort()).putShort(0).put(2).put(symbol.auxiliary.toByte())
            buffer.put(ByteArray(18 * symbol.auxiliary))
            name += symbol.name.length + 1
        }
        buffer.putInt(name)
        symbols.forEach { buffer.put(it.name.toByteArray()).put(0) }
        return buffer.array()
    }

    private fun archive(vararg members: Pair<String, ByteArray>): ByteArray = members.fold("!<arch>\n".toByteArray()) { all, (name, bytes) ->
        all + "$name/".padEnd(48).toByteArray() + bytes.size.toString().padEnd(10).toByteArray() + "`\n".toByteArray() + bytes + ByteArray(bytes.size and 1)
    }
}

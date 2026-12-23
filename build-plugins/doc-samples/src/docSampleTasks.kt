package io.github.yuroyami.kiteffmpeg.docsamples

import io.github.yuroyami.kiteffmpeg.buildtools.DocSamples
import java.nio.file.Path
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction

/** Writes the samples of [docs], [readme] and the KDoc in [librarySources] to [sourcesDir]. See [DocSamples]. */
@TaskAction
fun generateDocSamples(
    @Input docs: Path,
    @Input readme: Path,
    @Input librarySources: Path,
    @Output sourcesDir: Path,
) {
    DocSamples.generate(listOf(docs.toFile(), readme.toFile()), librarySources.toFile(), sourcesDir.toFile())
}

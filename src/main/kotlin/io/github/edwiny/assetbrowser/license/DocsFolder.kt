package io.github.edwiny.assetbrowser.license

import io.github.edwiny.assetbrowser.scan.Grouper
import java.nio.file.Files
import java.nio.file.Path

/**
 * A source's `docs/` folder ([Grouper.DOCS_DIR]): pack documentation (EULAs, readmes, UCS sheets) kept out of
 * the asset index but still read for licenses. `docs/<folder>/` belongs to every collection whose path
 * contains a folder of that name, the nearest one winning: `docs/Khron Studio - Fight Fury Vol 2/` serves
 * `FGHT/Khron Studio - Fight Fury Vol 2` and `GORE/Khron Studio - Fight Fury Vol 2` alike.
 */
class DocsFolder private constructor(private val folders: Map<String, Path>) {

    /** The docs folder for a collection (path relative to the source folder), or null. */
    fun forCollection(collectionRelPath: String): Path? =
        collectionRelPath.split('/').filter { it.isNotEmpty() }.asReversed().firstNotNullOfOrNull { folders[Grouper.normKey(it)] }

    companion object {
        /** Reads `<sourceDir>/docs/` (any letter case); null when there is none. */
        fun of(sourceDir: Path): DocsFolder? {
            val docs = try {
                Files.list(sourceDir).use { s ->
                    s.filter { Files.isDirectory(it) && it.fileName.toString().equals(Grouper.DOCS_DIR, ignoreCase = true) }.findFirst().orElse(null)
                }
            } catch (_: Exception) {
                null
            } ?: return null
            val folders = Files.list(docs).use { s -> s.filter { Files.isDirectory(it) }.toList() }
            return DocsFolder(folders.associateBy { Grouper.normKey(it.fileName.toString()) })
        }

        /** Files under [dir], relative and '/'-separated, as [LicenseDetector] expects. */
        fun files(dir: Path): List<String> =
            Files.walk(dir, 4).use { s -> s.filter { Files.isRegularFile(it) }.map { dir.relativize(it).toString().replace('\\', '/') }.toList() }
    }
}

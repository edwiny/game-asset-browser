package io.github.edwiny.assetbrowser.scan

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** Walks a root folder, skipping ignored directories/files. Unreadable entries are reported, not fatal. */
class Walker(private val rules: IgnoreRules) {
    data class Result(val files: List<WalkedFile>, val errors: List<String>)

    fun walk(root: Path, onProgress: (Int) -> Unit = {}): Result {
        val files = ArrayList<WalkedFile>(1 shl 16)
        val errors = ArrayList<String>()
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (dir != root && rules.ignoreDir(dir.fileName.toString())) return FileVisitResult.SKIP_SUBTREE
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isRegularFile || rules.ignoreFile(file.fileName.toString())) return FileVisitResult.CONTINUE
                val rel = root.relativize(file).joinToString("/") { it.toString() }
                files += WalkedFile(rel, attrs.size(), attrs.lastModifiedTime().toMillis())
                if (files.size % 2000 == 0) onProgress(files.size)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                errors += "$file: ${exc.message}"
                return FileVisitResult.CONTINUE
            }
        })
        onProgress(files.size)
        return Result(files, errors)
    }
}

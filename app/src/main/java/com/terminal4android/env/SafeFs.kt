package com.terminal4android.env

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.EnumSet

/**
 * Provides fail-safe filesystem operations for Terminal4Android.
 * Ensures strict boundary containment and mathematically prevents symlink traversal
 * outside designated sandbox directories.
 */
object SafeFs {

    /**
     * Recursively deletes [target] while strictly enforcing that it resides inside [boundary].
     * Never follows symbolic links. If a symbolic link is encountered (even to an external directory),
     * only the link node itself is deleted, leaving any referenced target completely untouched.
     *
     * @param target The file or directory to delete.
     * @param boundary The containment directory (e.g. context.filesDir).
     * @throws SecurityException if target is outside boundary or escapes it.
     */
    @Throws(SecurityException::class, IOException::class)
    fun deleteRecursivelySafe(target: File, boundary: File) {
        if (!target.exists()) return

        val boundaryCanonical = boundary.canonicalFile.toPath().normalize()
        val targetCanonical = target.canonicalFile.toPath().normalize()

        // Strict containment check
        if (!targetCanonical.startsWith(boundaryCanonical)) {
            throw SecurityException(
                "Refusing deletion: Target '${target.absolutePath}' (canonical: '$targetCanonical') " +
                        "is outside allowed sandbox boundary '$boundaryCanonical'"
            )
        }

        // Never allow deleting the boundary root itself if it's the app filesDir
        if (targetCanonical == boundaryCanonical) {
            throw SecurityException("Refusing deletion: Target is the root sandbox boundary itself")
        }

        val targetPath = target.toPath()

        // Walk without following symbolic links
        Files.walkFileTree(
            targetPath,
            EnumSet.noneOf(FileVisitOption::class.java),
            Int.MAX_VALUE,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    // Files.delete on a symlink deletes the symlink itself, never its target
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            }
        )
    }
}

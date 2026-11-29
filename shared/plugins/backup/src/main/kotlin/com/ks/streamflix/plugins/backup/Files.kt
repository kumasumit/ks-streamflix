package com.ks.streamflix.plugins.backup

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions

/** A language-file key saying why a backup or restore was refused. It never holds a secret. */
internal class BackupException(val code: String, cause: Throwable? = null) : Exception(code, cause)

/** POSIX: this user only. Windows: the data folder is in the user's own profile. */
internal fun ownerOnly(path: Path) {
    val mode = if (Files.isDirectory(path)) "rwx------" else "rw-------"
    runCatching { Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(mode)) }
}

internal fun privateDirectory(dir: Path): Path = Files.createDirectories(dir).also(::ownerOnly)

internal fun present(path: Path) = Files.exists(path, LinkOption.NOFOLLOW_LINKS)

/** Moves a file or folder within the data folder at once. */
internal fun move(from: Path, to: Path) {
    Files.createDirectories(to.parent)
    Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
}

/** Removes [path] and everything in it; links are removed, never followed. */
internal fun deleteTree(path: Path) {
    if (!present(path)) return
    Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            Files.delete(file)
            return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
            if (error != null) throw error
            Files.delete(dir)
            return FileVisitResult.CONTINUE
        }
    })
}

/** Written beside [file] and moved over it, so it is never half written; readable by its owner only. */
internal fun writeAtOnce(file: Path, bytes: ByteArray) {
    Files.createDirectories(file.parent)
    val part = file.resolveSibling("${file.fileName}.part")
    Files.deleteIfExists(part)
    Files.createFile(part)
    ownerOnly(part)
    java.nio.channels.FileChannel.open(part, java.nio.file.StandardOpenOption.WRITE).use { channel ->
        val buffer = java.nio.ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) channel.write(buffer)
        channel.force(true)
    }
    Files.move(part, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}

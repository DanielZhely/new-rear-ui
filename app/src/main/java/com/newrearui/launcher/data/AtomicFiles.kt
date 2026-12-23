package com.newrearui.launcher.data

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Publishes a complete private file only after its replacement was written successfully. */
internal object AtomicFiles {
    fun write(file: File, write: (OutputStream) -> Unit) {
        val parent = file.absoluteFile.parentFile ?: throw java.io.IOException("No parent directory")
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw java.io.IOException("Cannot create storage directory")
        }
        val safeName = file.name.ifEmpty { "tmp" }
        val pending = File.createTempFile(".$safeName-", ".tmp", parent)
        try {
            FileOutputStream(pending).use { out ->
                write(out)
                out.flush()
                runCatching { out.fd.sync() }
            }
            try {
                Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(pending.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            pending.delete()
        }
    }
}

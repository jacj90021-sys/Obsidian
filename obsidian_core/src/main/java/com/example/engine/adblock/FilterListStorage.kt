package com.example.engine.adblock

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Atomic, path-traversal-safe local file storage for validated filter lists.
 *
 * Files are written inside `<rootDir>/<safeId>.txt` via unique temporary files + `fsync` + atomic
 * rename so interrupted writes or failed downloads never corrupt previously working filter lists.
 */
class FilterListStorage(
  baseDirectory: File,
) {
  constructor(context: Context) : this(File(context.filesDir, RELATIVE_STORAGE_SUBDIR))

  private val rootDir: File = baseDirectory.canonicalFile

  fun resolveSafeFile(listId: String): File {
    require(SAFE_ID_REGEX.matches(listId)) {
      "Unsafe filter list ID rejected: '$listId'"
    }
    if (!rootDir.exists() && !rootDir.mkdirs()) {
      throw IOException("Unable to create filter list directory: $rootDir")
    }
    val target = File(rootDir, "$listId.txt").canonicalFile
    val rootPath = rootDir.toPath()
    val targetPath = target.toPath()
    require(targetPath.parent == rootPath && targetPath.startsWith(rootPath)) {
      "Path traversal attempt rejected for filter list ID: '$listId'"
    }
    return target
  }

  fun exists(listId: String): Boolean {
    return try {
      val file = resolveSafeFile(listId)
      file.isFile && file.length() > 0L
    } catch (_: IllegalArgumentException) {
      false
    }
  }

  fun writeAtomic(listId: String, validatedBytes: ByteArray): File {
    val target = resolveSafeFile(listId)
    val tempFile = File(rootDir, ".$listId.tmp.${UUID.randomUUID()}")
    try {
      FileOutputStream(tempFile).use { fos ->
        fos.write(validatedBytes)
        fos.flush()
        try {
          fos.fd.sync()
        } catch (_: IOException) {
          // Virtual/in-memory filesystems may not support fsync; write+flush already completed
        }
      }
      try {
        Files.move(
          tempFile.toPath(),
          target.toPath(),
          StandardCopyOption.REPLACE_EXISTING,
          StandardCopyOption.ATOMIC_MOVE,
        )
      } catch (_: AtomicMoveNotSupportedException) {
        Files.move(
          tempFile.toPath(),
          target.toPath(),
          StandardCopyOption.REPLACE_EXISTING,
        )
      }
      return target
    } finally {
      if (tempFile.exists()) {
        tempFile.delete()
      }
    }
  }

  fun readValidated(listId: String): ValidatedFilterList? {
    val file =
      try {
        resolveSafeFile(listId)
      } catch (_: IllegalArgumentException) {
        return null
      }
    if (!file.isFile) return null
    val bytes =
      try {
        if (file.length() > FilterListValidator.MAX_LIST_SIZE_BYTES) return null
        file.readBytes()
      } catch (_: IOException) {
        return null
      }
    return when (val validated = FilterListValidator.validate(bytes)) {
      is FilterListValidationResult.Valid -> validated.list
      is FilterListValidationResult.Invalid -> null
    }
  }

  fun delete(listId: String): Boolean {
    return try {
      val file = resolveSafeFile(listId)
      !file.exists() || file.delete()
    } catch (_: IllegalArgumentException) {
      false
    }
  }

  companion object {
    const val RELATIVE_STORAGE_SUBDIR = "adblock/lists"
    val SAFE_ID_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,47}$")
  }
}

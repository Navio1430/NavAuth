/*
 * NavAuth
 * Copyright © 2026 Oliwier Fijas (Navio1430)
 *
 * NavAuth is free software; You can redistribute it and/or modify it under the terms of:
 * the GNU Affero General Public License version 3 as published by the Free Software Foundation.
 *
 * NavAuth is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with NavAuth. If not, see <https://www.gnu.org/licenses/>
 * and navigate to version 3 of the GNU Affero General Public License.
 *
 */

package pl.spcode.navauth.common.config.migration

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.CopyOption
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFileAttributeView

/** Writes the files of a config migration. Tests replace it to stop a migration midway. */
internal interface ConfigFileStore {

  /**
   * Writes [content] to [target] so that a reader (or a restart after a crash) finds the old file
   * or the new one, never a part of it, where the file system allows it (see
   * [AtomicConfigFileStore]); the caller keeps a backup of what [target] held. A new [target] gets
   * the POSIX permissions of [permissionsOf]: config files may hold the database password.
   */
  fun write(target: Path, content: ByteArray, permissionsOf: Path)

  /** Renames [source] to [target] in the same folder; fails when [target] exists. */
  fun move(source: Path, target: Path) {
    Files.move(source, target)
  }

  /** Deletes [file]. */
  fun delete(file: Path) {
    Files.delete(file)
  }
}

/**
 * Writes a temporary file next to the target, flushes it to disk, then moves it over the target.
 *
 * The content is written into the target in place instead (not atomic) when the target is a link
 * ([ConfigFileLinks.isLinked]: moving over it would cut the link) or when the move fails, for
 * example over a file mounted on its own (a rename onto a mount point fails) or one another program
 * holds open. The temporary file never stays: it may hold the database password.
 */
internal class AtomicConfigFileStore(
  private val move: (Path, Path, CopyOption) -> Unit = { from, to, option ->
    Files.move(from, to, option)
  }
) : ConfigFileStore {

  override fun write(target: Path, content: ByteArray, permissionsOf: Path) {
    if (ConfigFileLinks.isLinked(target)) {
      writeInPlace(target, content, permissionsOf)
      return
    }
    val temporary = target.resolveSibling("${target.fileName}.tmp")
    try {
      writeFile(temporary, content, permissionsOf)
      try {
        replace(temporary, target)
      } catch (e: FileSystemException) {
        try {
          writeInPlace(target, content, permissionsOf)
        } catch (inPlace: IOException) {
          inPlace.addSuppressed(e)
          throw inPlace
        }
      }
    } finally {
      Files.deleteIfExists(temporary)
    }
  }

  private fun replace(temporary: Path, target: Path) {
    try {
      move(temporary, target, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: AtomicMoveNotSupportedException) {
      move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
    }
  }

  /** Writes into [target] itself (through a link); an existing file keeps its permissions. */
  private fun writeInPlace(target: Path, content: ByteArray, permissionsOf: Path) {
    writeFile(target, content, if (Files.exists(target)) null else permissionsOf)
  }

  /** Writes [content] to [file], flushed to disk, with the permissions of [permissionsOf]. */
  private fun writeFile(file: Path, content: ByteArray, permissionsOf: Path?) {
    FileChannel.open(
        file,
        StandardOpenOption.CREATE,
        StandardOpenOption.TRUNCATE_EXISTING,
        StandardOpenOption.WRITE,
      )
      .use { channel ->
        if (permissionsOf != null) copyPosixPermissions(permissionsOf, file)
        val buffer = ByteBuffer.wrap(content)
        while (buffer.hasRemaining()) channel.write(buffer)
        channel.force(true)
      }
  }

  private fun copyPosixPermissions(from: Path, to: Path) {
    if (Files.getFileAttributeView(to, PosixFileAttributeView::class.java) == null) return
    if (!Files.exists(from)) return
    Files.setPosixFilePermissions(to, Files.getPosixFilePermissions(from))
  }
}

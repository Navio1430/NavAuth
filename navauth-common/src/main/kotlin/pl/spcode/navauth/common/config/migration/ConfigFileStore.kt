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

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFileAttributeView

/** Writes the files of a config migration. Tests replace it to stop a migration midway. */
internal fun interface ConfigFileStore {

  /**
   * Writes [content] to [target] so that a reader (or a restart after a crash) finds the old file
   * or the new one, never a part of it. On a POSIX file system [target] gets the permissions of
   * [permissionsOf]: config files may hold the database password.
   */
  fun write(target: Path, content: ByteArray, permissionsOf: Path)
}

/**
 * Writes a temporary file next to the target, flushes it to disk, then moves it over the target.
 */
internal object AtomicConfigFileStore : ConfigFileStore {

  override fun write(target: Path, content: ByteArray, permissionsOf: Path) {
    val temporary = target.resolveSibling("${target.fileName}.tmp")
    FileChannel.open(
        temporary,
        StandardOpenOption.CREATE,
        StandardOpenOption.TRUNCATE_EXISTING,
        StandardOpenOption.WRITE,
      )
      .use { channel ->
        copyPosixPermissions(permissionsOf, temporary)
        val buffer = ByteBuffer.wrap(content)
        while (buffer.hasRemaining()) channel.write(buffer)
        channel.force(true)
      }
    try {
      Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: AtomicMoveNotSupportedException) {
      Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
    }
  }

  private fun copyPosixPermissions(from: Path, to: Path) {
    if (Files.getFileAttributeView(to, PosixFileAttributeView::class.java) == null) return
    if (!Files.exists(from)) return
    Files.setPosixFilePermissions(to, Files.getPosixFilePermissions(from))
  }
}

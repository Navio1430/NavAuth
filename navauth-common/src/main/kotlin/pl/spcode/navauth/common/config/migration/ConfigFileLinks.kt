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
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Whether a config file is tied to other places: a link, or a mount of its own. Hard links and
 * mounts are found where the system tells (link count on POSIX, `/proc/self/mountinfo` on Linux);
 * on Windows only symbolic links are.
 */
internal object ConfigFileLinks {

  private val mountInfo: Path = Path.of("/proc/self/mountinfo")
  private val escapedCharacter = Regex("""\\([0-7]{3})""")

  /** Whether moving a new file over [file] would cut a link: a symbolic or a hard link. */
  fun isLinked(file: Path): Boolean = Files.isSymbolicLink(file) || linkCount(file) > 1

  /**
   * Why [file] may be shared with other proxies, or with a container that is recreated, in words
   * for the admin ("a symbolic link"); null for a plain file of its folder.
   */
  fun sharedReason(file: Path): String? =
    reason(
      symbolicLink = Files.isSymbolicLink(file),
      links = linkCount(file),
      mountPoint = isMountPoint(file),
    )

  fun reason(symbolicLink: Boolean, links: Int, mountPoint: Boolean): String? =
    when {
      symbolicLink -> "a symbolic link"
      links > 1 -> "a hard link (one file with $links names)"
      mountPoint -> "mounted on its own (a mount point, as a single-file Docker volume is)"
      else -> null
    }

  /** The mount points listed in the lines of `/proc/self/mountinfo` (fifth field, unescaped). */
  fun mountPoints(lines: List<String>): Set<String> =
    lines
      .mapNotNull { it.split(' ').getOrNull(4) }
      .map { field ->
        escapedCharacter.replace(field) { it.groupValues[1].toInt(8).toChar().toString() }
      }
      .toSet()

  private fun linkCount(file: Path): Int =
    try {
      (Files.getAttribute(file, "unix:nlink", LinkOption.NOFOLLOW_LINKS) as? Number)?.toInt() ?: 1
    } catch (e: UnsupportedOperationException) {
      1 // no POSIX attributes (Windows)
    } catch (e: IllegalArgumentException) {
      1
    } catch (e: IOException) {
      1 // the file does not exist
    }

  private fun isMountPoint(file: Path): Boolean {
    if (!Files.isReadable(mountInfo)) return false
    return try {
      file.toRealPath().toString() in mountPoints(Files.readAllLines(mountInfo))
    } catch (e: IOException) {
      false
    }
  }
}

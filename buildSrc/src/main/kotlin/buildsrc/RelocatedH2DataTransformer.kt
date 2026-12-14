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

package buildsrc

import com.github.jengelman.gradle.plugins.shadow.transformers.ResourceTransformer
import com.github.jengelman.gradle.plugins.shadow.transformers.TransformerContext
import java.io.ByteArrayOutputStream
import java.util.GregorianCalendar
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.apache.tools.zip.ZipEntry as JarEntry
import org.apache.tools.zip.ZipOutputStream as JarOutputStream
import org.gradle.api.file.FileTreeElement
import org.gradle.api.tasks.Input

/**
 * H2 keeps its error messages (and its web console's files) inside `org/h2/util/data.zip` and finds
 * an entry by its path, a string constant the relocation rewrites to `<prefix>/org/h2/...`. The
 * entries inside the zip would keep their old paths, so the relocated H2 found none of its messages
 * ("Message 23505 not found"). This writes `data.zip` at its relocated path, its `org/h2/` entries
 * under [prefix] too.
 *
 * @param prefix the relocation prefix as a path, e.g. `pl/spcode/navauth/lib`
 */
class RelocatedH2DataTransformer(@get:Input val prefix: String) : ResourceTransformer {

  private var data: ByteArray? = null

  override fun canTransformResource(element: FileTreeElement): Boolean =
    element.path == DATA_ZIP || element.path == "$prefix/$DATA_ZIP"

  override fun transform(context: TransformerContext) {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zipOut ->
      val zipIn = ZipInputStream(context.inputStream)
      while (true) {
        val entry = zipIn.nextEntry ?: break
        val name = if (entry.name.startsWith("org/h2/")) "$prefix/${entry.name}" else entry.name
        zipOut.putNextEntry(ZipEntry(name).apply { time = entry.time })
        zipIn.copyTo(zipOut)
        zipOut.closeEntry()
      }
    }
    data = out.toByteArray()
  }

  override fun hasTransformedResource(): Boolean = data != null

  override fun modifyOutputStream(os: JarOutputStream, preserveFileTimestamps: Boolean) {
    // the time Shadow gives every entry when it does not preserve file timestamps
    os.putNextEntry(
      JarEntry("$prefix/$DATA_ZIP").apply {
        time = GregorianCalendar(1980, 1, 1, 0, 0, 0).timeInMillis
      }
    )
    os.write(requireNotNull(data))
    os.closeEntry()
  }

  private companion object {
    const val DATA_ZIP = "org/h2/util/data.zip"
  }
}

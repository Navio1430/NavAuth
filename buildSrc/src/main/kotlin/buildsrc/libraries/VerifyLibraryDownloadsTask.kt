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

package buildsrc.libraries

import groovy.json.JsonSlurper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Downloads every library of `libraries.json` from Maven Central, as the standard jar does by default,
 * and checks its size and SHA-256: a release whose standard jar could not start is caught before it
 * ships. Needs the internet; the release workflow runs it.
 */
@DisableCachingByDefault(because = "checks a remote repository")
abstract class VerifyLibraryDownloadsTask : DefaultTask() {

  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val manifestFile: RegularFileProperty

  @TaskAction
  fun verify() {
    @Suppress("UNCHECKED_CAST")
    val manifest = JsonSlurper().parse(manifestFile.get().asFile) as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    val files =
      (manifest["libraries"] as List<Map<String, Any?>>) +
        (manifest["relocator"] as List<Map<String, Any?>>)
    val client =
      HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(20))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    val problems = mutableListOf<String>()
    for (file in files) {
      val path = file["path"] as String
      val uri = URI.create(MAVEN_CENTRAL + path)
      val request =
        HttpRequest.newBuilder(uri)
          .timeout(Duration.ofMinutes(2))
          .header("User-Agent", "NavAuth build (+https://github.com/Navio1430/NavAuth)")
          .build()
      val response = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
      if (response.statusCode() != 200) {
        problems += "$path: HTTP ${response.statusCode()}"
        continue
      }
      val body = response.body()
      val sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body))
      if (body.size.toLong() != (file["size"] as Number).toLong() || sha256 != file["sha256"]) {
        problems += "$path: ${body.size} bytes, SHA-256 $sha256 (pinned: ${file["size"]}, ${file["sha256"]})"
      }
    }
    if (problems.isNotEmpty()) {
      throw GradleException(
        "Maven Central does not serve the pinned libraries:\n  " + problems.joinToString("\n  ")
      )
    }
    logger.lifecycle("All ${files.size} pinned libraries match Maven Central")
  }

  private companion object {
    const val MAVEN_CENTRAL = "https://repo.maven.apache.org/maven2/"
  }
}

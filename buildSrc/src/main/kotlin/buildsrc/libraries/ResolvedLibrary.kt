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

import java.io.File
import java.io.Serializable
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.api.internal.artifacts.result.ResolvedComponentResultInternal

/** A library file Gradle resolved, with where it came from. */
data class ResolvedLibrary(
  val group: String,
  val name: String,
  val version: String,
  val file: File,
  /** URL of the repository Gradle resolved it from, `null` when unknown. */
  val repositoryUrl: String?,
) : Serializable {

  val id: String
    get() = "$group:$name:$version"

  /** The file's path in a Maven repository (also its path under `plugins/navauth/libraries/`). */
  val repositoryPath: String
    get() = "${group.replace('.', '/')}/$name/$version/${file.name}"

  val fromMavenCentral: Boolean
    get() = repositoryUrl != null && repositoryUrl.trimEnd('/') in MAVEN_CENTRAL_URLS

  /** What decides the task's inputs besides the file's content. */
  val key: String
    get() = "$id|${file.name}|$repositoryUrl"

  companion object {
    private const val serialVersionUID = 1L

    val MAVEN_CENTRAL_URLS =
      setOf("https://repo.maven.apache.org/maven2", "https://repo1.maven.org/maven2")

    /**
     * The module artifacts of [configuration] (project artifacts left out), in the order of
     * [order] when given. The repository comes from Gradle's resolution result: Gradle has no
     * public API for it, so a Gradle update that removes it fails the build here.
     */
    fun of(project: Project, configuration: Configuration, order: List<File>?): List<ResolvedLibrary> {
      val repositoryUrls =
        project.repositories.withType(MavenArtifactRepository::class.java).associate {
          it.name to it.url.toString()
        }
      val repositoryOfComponent =
        configuration.incoming.resolutionResult.allComponents.associate { component ->
          val name =
            (component as? ResolvedComponentResultInternal)?.repositoryName
              ?: if (component.id is ProjectComponentIdentifier) null
              else
                throw GradleException(
                  "Gradle did not say which repository ${component.id} came from; the standard jar " +
                    "needs it to decide what is downloaded at runtime"
                )
          component.id to name
        }
      val libraries =
        configuration.incoming.artifacts.artifacts.mapNotNull { artifact ->
          when (val id = artifact.id.componentIdentifier) {
            is ProjectComponentIdentifier -> null
            is ModuleComponentIdentifier ->
              ResolvedLibrary(
                id.group,
                id.module,
                id.version,
                artifact.file,
                repositoryOfComponent[id]?.let { repositoryUrls[it] },
              )
            else -> throw GradleException("unsupported dependency of the fat jar: $id")
          }
        }
      if (order == null) {
        return libraries
      }
      val byFile = libraries.associateBy { it.file }
      return order.mapNotNull { byFile[it] }
    }
  }
}

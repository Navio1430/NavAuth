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

package pl.spcode.navauth.loader;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import pl.spcode.navauth.loader.library.LibraryLoadException;

/**
 * Adds the relocated libraries to NavAuth's own plugin class loader, so NavAuth's classes and the
 * plugins that depend on NavAuth see them as in the full jar.
 *
 * <p>{@code PluginManager.addToClasspath} needs the plugin instance Velocity registers after the
 * constructor; the libraries must be there earlier (plugins that depend on NavAuth are created
 * right after it and may use its Kotlin classes). So this calls the method that {@code
 * addToClasspath} calls itself, {@code addPath(Path)} of Velocity's plugin class loader.
 */
final class PluginClasspath {

  private PluginClasspath() {}

  static void addAll(ClassLoader pluginClassLoader, List<Path> jars) throws LibraryLoadException {
    Method addPath;
    try {
      addPath = pluginClassLoader.getClass().getDeclaredMethod("addPath", Path.class);
      addPath.setAccessible(true);
    } catch (ReflectiveOperationException | RuntimeException e) {
      throw new LibraryLoadException(
          "this Velocity version does not let NavAuth add its libraries ("
              + pluginClassLoader.getClass().getName()
              + " has no addPath); use the full NavAuth jar",
          e);
    }
    for (Path jar : jars) {
      try {
        addPath.invoke(pluginClassLoader, jar);
      } catch (ReflectiveOperationException e) {
        throw new LibraryLoadException("cannot add " + jar.getFileName() + " to NavAuth: " + e, e);
      }
    }
  }
}

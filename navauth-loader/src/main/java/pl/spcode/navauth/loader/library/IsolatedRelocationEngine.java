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

package pl.spcode.navauth.loader.library;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Runs the relocator ({@code pl.spcode.navauth.loader.relocation.JarRelocator}) in its own class
 * loader: the verified ASM jars and the loader's own jar, with only the JDK as parent. ASM never
 * reaches NavAuth's or another plugin's class path, and nothing of NavAuth leaks into the
 * relocator. Only JDK types cross the boundary.
 */
public final class IsolatedRelocationEngine implements RelocationEngine {

  static final String RELOCATOR_CLASS = "pl.spcode.navauth.loader.relocation.JarRelocator";

  private final URLClassLoader classLoader;
  private final Method relocate;
  private final Map<String, Object> rules;

  public IsolatedRelocationEngine(
      List<Path> relocatorJars, URL loaderJar, Map<String, Object> rules) throws IOException {
    List<URL> urls = new ArrayList<>();
    for (Path jar : relocatorJars) {
      urls.add(jar.toUri().toURL());
    }
    urls.add(loaderJar);
    this.classLoader =
        new URLClassLoader(
            "NavAuth library relocator",
            urls.toArray(new URL[0]),
            ClassLoader.getPlatformClassLoader());
    this.rules = rules;
    try {
      Class<?> relocator = Class.forName(RELOCATOR_CLASS, true, classLoader);
      this.relocate = relocator.getMethod("relocate", Path.class, Path.class, Map.class);
    } catch (ReflectiveOperationException | LinkageError e) {
      classLoader.close();
      throw new IOException("cannot start the library relocator: " + e, e);
    }
  }

  @Override
  public void relocate(Path input, Path output) throws IOException {
    try {
      relocate.invoke(null, input, output, rules);
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof IOException io) {
        throw io;
      }
      throw new IOException("relocating " + input.getFileName() + " failed: " + e.getCause(), e);
    } catch (IllegalAccessException e) {
      throw new IOException("cannot run the library relocator: " + e, e);
    }
  }

  @Override
  public void close() throws IOException {
    classLoader.close();
  }
}

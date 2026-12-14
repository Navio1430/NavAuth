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

package pl.spcode.navauth.loader.relocation;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * One relocation of the build ({@code kotlin} → {@code pl.spcode.navauth.lib.kotlin}), with the
 * same matching as the build's shading: a prefix match on the path (so {@code kotlin} also covers
 * {@code kotlinx}), includes and excludes, and a first-match regex replacement.
 */
final class RelocationRule {

  private final String pathPattern;
  private final String shadedPattern;
  private final String shadedPathPattern;
  private final Pattern classRegex;
  private final Pattern pathRegex;
  private final List<String> includes;
  private final List<String> excludes;

  RelocationRule(
      String pattern,
      String pathPattern,
      String shadedPattern,
      String shadedPathPattern,
      List<String> includes,
      List<String> excludes) {
    this.pathPattern = pathPattern;
    this.shadedPattern = shadedPattern;
    this.shadedPathPattern = shadedPathPattern;
    this.classRegex = Pattern.compile(pattern);
    this.pathRegex = Pattern.compile(pathPattern);
    this.includes = List.copyOf(includes);
    this.excludes = List.copyOf(excludes);
  }

  @SuppressWarnings("unchecked")
  static RelocationRule fromMap(Map<String, Object> map) {
    return new RelocationRule(
        (String) map.get("pattern"),
        (String) map.get("pathPattern"),
        (String) map.get("shadedPattern"),
        (String) map.get("shadedPathPattern"),
        (List<String>) map.get("includes"),
        (List<String>) map.get("excludes"));
  }

  boolean canRelocatePath(String path) {
    if (path.length() < pathPattern.length()) {
      return false;
    }
    String adjusted = path.endsWith(".class") ? path.substring(0, path.length() - 6) : path;
    if (adjusted.isEmpty()) {
      return false;
    }
    if (adjusted.startsWith("/")) {
      adjusted = adjusted.substring(1);
    }
    return isIncluded(adjusted) && !isExcluded(adjusted) && adjusted.startsWith(pathPattern);
  }

  boolean canRelocateClass(String className) {
    return className.indexOf('/') < 0 && canRelocatePath(className.replace('.', '/'));
  }

  String relocatePath(String path) {
    return pathRegex.matcher(path).replaceFirst(shadedPathPattern);
  }

  String relocateClass(String className) {
    return classRegex.matcher(className).replaceFirst(shadedPattern);
  }

  private boolean isIncluded(String path) {
    if (includes.isEmpty()) {
      return true;
    }
    for (String include : includes) {
      if (PathMatcher.matchPath(include, path)) {
        return true;
      }
    }
    return false;
  }

  private boolean isExcluded(String path) {
    for (String exclude : excludes) {
      if (PathMatcher.matchPath(exclude, path)) {
        return true;
      }
    }
    return false;
  }
}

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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The build's relocation rules in their order; the first rule that matches a name wins. Class
 * names, descriptors and string constants are mapped exactly as the build's shading maps them, so a
 * relocated library class has the same bytes as in the full jar.
 */
final class Relocators {

  /** A type in a descriptor or signature: {@code [Lkotlin/Unit;}, {@code (Lorg/h2/Driver;}. */
  private static final Pattern CLASS_PATTERN = Pattern.compile("([\\[()BCDFIJSZ]*)?L([^;]+);?");

  private final List<RelocationRule> rules;

  Relocators(List<RelocationRule> rules) {
    this.rules = List.copyOf(rules);
  }

  boolean isEmpty() {
    return rules.isEmpty();
  }

  String relocatePath(String path) {
    for (RelocationRule rule : rules) {
      if (rule.canRelocatePath(path)) {
        return rule.relocatePath(path);
      }
    }
    return path;
  }

  String relocateClass(String className) {
    for (RelocationRule rule : rules) {
      if (rule.canRelocateClass(className)) {
        return rule.relocateClass(className);
      }
    }
    return className;
  }

  /** A name that may be a list of types separated by {@code ;}. */
  String mapName(String name) {
    String[] parts = name.split(";", -1);
    for (int i = 0; i < parts.length; i++) {
      parts[i] = mapSingle(parts[i]);
    }
    return String.join(";", parts);
  }

  private String mapSingle(String name) {
    String newName = name;
    String prefix = "";
    Matcher matcher = CLASS_PATTERN.matcher(newName);
    if (matcher.matches()) {
      prefix = matcher.group(1) + "L";
      newName = matcher.group(2);
    }
    for (RelocationRule rule : rules) {
      if (rule.canRelocateClass(newName)) {
        return prefix + rule.relocateClass(newName);
      } else if (rule.canRelocatePath(newName)) {
        return prefix + rule.relocatePath(newName);
      }
    }
    return name;
  }
}

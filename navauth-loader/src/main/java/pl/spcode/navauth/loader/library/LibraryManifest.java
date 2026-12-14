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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * {@code META-INF/navauth/libraries.json} of the standard jar, written by the build: the libraries
 * with their SHA-256, the relocation rules and the class NavAuth starts with.
 */
public record LibraryManifest(
    String version,
    String mainClass,
    Map<String, Object> rules,
    List<Library> libraries,
    List<Library> relocator) {

  public static final int FORMAT = 1;

  private static final Pattern REPOSITORY_PATH =
      Pattern.compile("[A-Za-z0-9_+-][A-Za-z0-9._+-]*(/[A-Za-z0-9_+-][A-Za-z0-9._+-]*)*\\.jar");
  private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9_+-][A-Za-z0-9._+-]*\\.jar");
  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

  public static LibraryManifest read(InputStream in) throws LibraryLoadException {
    try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
      JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
      int format = root.get("format").getAsInt();
      if (format != FORMAT) {
        throw new LibraryLoadException(
            "the library list has format " + format + ", this loader reads " + FORMAT);
      }
      List<Library> libraries = new ArrayList<>();
      for (JsonElement element : root.getAsJsonArray("libraries")) {
        libraries.add(library(element.getAsJsonObject(), true));
      }
      List<Library> relocator = new ArrayList<>();
      for (JsonElement element : root.getAsJsonArray("relocator")) {
        relocator.add(library(element.getAsJsonObject(), false));
      }
      return new LibraryManifest(
          root.get("version").getAsString(),
          root.get("main").getAsString(),
          rules(root.getAsJsonObject("rules")),
          List.copyOf(libraries),
          List.copyOf(relocator));
    } catch (IOException | RuntimeException e) {
      throw new LibraryLoadException("the jar's library list cannot be read: " + e, e);
    }
  }

  private static Library library(JsonObject json, boolean relocated) throws LibraryLoadException {
    String id = json.get("id").getAsString();
    String path = json.get("path").getAsString();
    long size = json.get("size").getAsLong();
    String sha256 = json.get("sha256").getAsString();
    String relocatedFile = relocated ? json.get("relocatedFile").getAsString() : null;
    String relocatedDigest = relocated ? json.get("relocatedDigest").getAsString() : null;
    boolean valid =
        REPOSITORY_PATH.matcher(path).matches()
            && !path.contains("..")
            && size > 0
            && SHA256.matcher(sha256).matches()
            && (!relocated
                || (FILE_NAME.matcher(relocatedFile).matches()
                    && !relocatedFile.contains("..")
                    && SHA256.matcher(relocatedDigest).matches()));
    if (!valid) {
      throw new LibraryLoadException("invalid library entry in the jar's library list: " + id);
    }
    return new Library(id, path, size, sha256, relocatedFile, relocatedDigest);
  }

  /** The rules as plain JDK collections: they are handed to the relocator's class loader. */
  private static Map<String, Object> rules(JsonObject json) {
    List<Object> relocations = new ArrayList<>();
    for (JsonElement element : json.getAsJsonArray("relocations")) {
      JsonObject rule = element.getAsJsonObject();
      Map<String, Object> map = new LinkedHashMap<>();
      for (String key : List.of("pattern", "pathPattern", "shadedPattern", "shadedPathPattern")) {
        map.put(key, rule.get(key).getAsString());
      }
      map.put("includes", strings(rule.getAsJsonArray("includes")));
      map.put("excludes", strings(rule.getAsJsonArray("excludes")));
      relocations.add(map);
    }
    Map<String, Object> rules = new LinkedHashMap<>();
    rules.put("relocations", relocations);
    rules.put("drop", strings(json.getAsJsonArray("drop")));
    rules.put("multiRelease", json.get("multiRelease").getAsBoolean());
    return rules;
  }

  private static List<String> strings(JsonArray array) {
    List<String> strings = new ArrayList<>();
    for (JsonElement element : array) {
      strings.add(element.getAsString());
    }
    return strings;
  }
}

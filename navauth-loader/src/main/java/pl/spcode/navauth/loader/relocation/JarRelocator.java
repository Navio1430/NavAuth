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

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.commons.ClassRemapper;

/**
 * Writes a library jar with the build's relocation rules applied, as the build's shading does for
 * the full jar: classes remapped, resource paths relocated, service files renamed and rewritten,
 * excluded entries dropped, a minimal manifest. The output is the same for the same input and
 * rules, so its digest can be pinned at build time.
 *
 * <p>Runs only in an isolated class loader next to the ASM jars ({@code LibraryRelocator}); only
 * JDK types cross that boundary.
 */
public final class JarRelocator {

  private static final String MANIFEST = "META-INF/MANIFEST.MF";
  private static final String SERVICES = "META-INF/services/";
  private static final String GROOVY_EXTENSION_MODULE =
      "META-INF/services/org.codehaus.groovy.runtime.ExtensionModule";
  private static final Pattern MULTI_RELEASE_PREFIX = Pattern.compile("^META-INF/versions/\\d+/");
  private static final LocalDateTime ENTRY_TIME = LocalDateTime.of(1980, 2, 1, 0, 0);

  private final Relocators relocators;
  private final List<Pattern> drop;
  private final boolean multiRelease;

  private JarRelocator(Relocators relocators, List<Pattern> drop, boolean multiRelease) {
    this.relocators = relocators;
    this.drop = drop;
    this.multiRelease = multiRelease;
  }

  /**
   * @param rules {@code relocations} (list of maps: {@code pattern}, {@code pathPattern}, {@code
   *     shadedPattern}, {@code shadedPathPattern}, {@code includes}, {@code excludes}), {@code
   *     drop} (regular expressions of entry names left out), {@code multiRelease}
   */
  @SuppressWarnings("unchecked")
  public static void relocate(Path input, Path output, Map<String, Object> rules)
      throws IOException {
    List<RelocationRule> relocations = new ArrayList<>();
    for (Map<String, Object> map : (List<Map<String, Object>>) rules.get("relocations")) {
      relocations.add(RelocationRule.fromMap(map));
    }
    List<Pattern> drop = new ArrayList<>();
    for (String regex : (List<String>) rules.get("drop")) {
      drop.add(Pattern.compile(regex));
    }
    boolean multiRelease = Boolean.TRUE.equals(rules.get("multiRelease"));
    new JarRelocator(new Relocators(relocations), drop, multiRelease).run(input, output);
  }

  private void run(Path input, Path output) throws IOException {
    Set<String> written = new HashSet<>();
    List<String> order = new ArrayList<>();
    Map<String, Set<String>> services = new LinkedHashMap<>();

    try (ZipFile zip = new ZipFile(input.toFile());
        OutputStream fileOut = Files.newOutputStream(output);
        ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(fileOut))) {
      write(out, MANIFEST, manifest(), written, order);

      Enumeration<? extends ZipEntry> entries = zip.entries();
      while (entries.hasMoreElements()) {
        ZipEntry entry = entries.nextElement();
        String name = entry.getName();
        checkEntryName(name);
        if (entry.isDirectory() || name.equals(MANIFEST) || isDropped(name)) {
          continue;
        }
        byte[] bytes;
        try (InputStream in = zip.getInputStream(entry)) {
          bytes = in.readAllBytes();
        }
        if (name.endsWith(".class")) {
          writeClass(out, name, bytes, written, order);
        } else if (name.startsWith(SERVICES) && !name.equals(GROOVY_EXTENSION_MODULE)) {
          addService(services, relocators.relocatePath(name), bytes);
        } else {
          write(out, relocators.relocatePath(name), bytes, written, order);
        }
      }

      for (Map.Entry<String, Set<String>> service : services.entrySet()) {
        byte[] bytes = String.join("\n", service.getValue()).getBytes(StandardCharsets.UTF_8);
        write(out, service.getKey(), bytes, written, order);
      }
      writeDirectories(out, order);
    }
  }

  private void writeClass(
      ZipOutputStream out, String name, byte[] bytes, Set<String> written, List<String> order)
      throws IOException {
    if (relocators.isEmpty()) {
      write(out, name, bytes, written, order);
      return;
    }
    Matcher matcher = MULTI_RELEASE_PREFIX.matcher(name);
    String prefix = matcher.find() ? matcher.group() : "";
    String relocatedName = prefix + relocators.relocatePath(name.substring(prefix.length()));
    write(out, relocatedName, remapClass(name, bytes), written, order);
  }

  private byte[] remapClass(String name, byte[] bytes) throws IOException {
    RelocatingRemapper remapper = new RelocatingRemapper(relocators);
    try {
      ClassWriter writer = new ClassWriter(0);
      new ClassReader(bytes).accept(new ClassRemapper(writer, remapper), ClassReader.EXPAND_FRAMES);
      return remapper.isModified() ? writer.toByteArray() : bytes;
    } catch (RuntimeException e) {
      throw new IOException("cannot relocate class " + name, e);
    }
  }

  private void addService(Map<String, Set<String>> services, String path, byte[] bytes)
      throws IOException {
    String key = SERVICES + relocators.relocateClass(path.substring(SERVICES.length()));
    Set<String> lines = services.computeIfAbsent(key, k -> new LinkedHashSet<>());
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        lines.add(relocators.relocateClass(line));
      }
    }
  }

  private byte[] manifest() {
    String text = "Manifest-Version: 1.0\r\n" + (multiRelease ? "Multi-Release: true\r\n" : "");
    return (text + "\r\n").getBytes(StandardCharsets.UTF_8);
  }

  private boolean isDropped(String name) {
    for (Pattern pattern : drop) {
      if (pattern.matcher(name).matches()) {
        return true;
      }
    }
    return false;
  }

  /** Entries are never written to disk by name, but a name that escapes a folder is refused. */
  static void checkEntryName(String name) throws IOException {
    boolean unsafe =
        name.isEmpty()
            || name.startsWith("/")
            || name.indexOf('\\') >= 0
            || name.indexOf('\0') >= 0
            || (name.length() > 1 && name.charAt(1) == ':');
    if (!unsafe) {
      for (String segment : name.split("/", -1)) {
        if (segment.equals("..")) {
          unsafe = true;
          break;
        }
      }
    }
    if (unsafe) {
      throw new IOException("unsafe entry name in jar: " + name);
    }
  }

  private static void write(
      ZipOutputStream out, String name, byte[] bytes, Set<String> written, List<String> order)
      throws IOException {
    if (!written.add(name)) {
      // the first entry of a name wins, as in the full jar
      return;
    }
    order.add(name);
    ZipEntry entry = new ZipEntry(name);
    entry.setTimeLocal(ENTRY_TIME);
    out.putNextEntry(entry);
    out.write(bytes);
    out.closeEntry();
  }

  private static void writeDirectories(ZipOutputStream out, List<String> files) throws IOException {
    Set<String> added = new HashSet<>(files);
    for (String file : files) {
      String parent = file;
      while (true) {
        int slash = parent.lastIndexOf('/');
        if (slash <= 0) {
          break;
        }
        parent = parent.substring(0, slash);
        if (!added.add(parent + "/")) {
          break;
        }
        ZipEntry entry = new ZipEntry(parent + "/");
        entry.setTimeLocal(ENTRY_TIME);
        out.putNextEntry(entry);
        out.closeEntry();
      }
    }
  }
}

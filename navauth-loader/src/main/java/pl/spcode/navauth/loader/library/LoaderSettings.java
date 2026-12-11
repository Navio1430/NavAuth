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
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * {@code plugins/navauth/libraries.properties}, created on the first start. A system property
 * ({@code -Dnavauth.libraries.repositories=...}, {@code -Dnavauth.libraries.download=false})
 * overrides the file's value. It is not part of {@code general.yml}: the YAML library is one of the
 * libraries it downloads.
 */
public record LoaderSettings(List<Repository> repositories, boolean download) {

  public static final String FILE_NAME = "libraries.properties";
  public static final String REPOSITORIES = "repositories";
  public static final String DOWNLOAD = "download";
  public static final String SYSTEM_PROPERTY_PREFIX = "navauth.libraries.";

  static final String DEFAULT_FILE =
      """
      # Library downloads of the lite NavAuth jar (navauth-velocity-<version>-lite.jar).
      # The full jar needs no downloads and ignores this file.
      #
      # Every library is checked against a SHA-256 built into the NavAuth jar, wherever it comes
      # from: a file that does not match is never used. A system property overrides a value here,
      # e.g. -Dnavauth.libraries.repositories=https://mirror.example.com/maven2/
      #
      # Maven repositories to download from, tried in order, separated by commas.
      # Only https:// addresses, without a user name or password.
      repositories=%s
      # false: never download; NavAuth only uses library files already in plugins/navauth/libraries/
      download=true
      """
          .formatted(Repository.MAVEN_CENTRAL);

  public static LoaderSettings load(Path file, Properties systemProperties, LoaderLog log)
      throws LibraryLoadException {
    Properties properties = new Properties();
    try {
      if (Files.exists(file)) {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
          properties.load(reader);
        }
      } else {
        Files.createDirectories(file.getParent());
        Files.writeString(file, DEFAULT_FILE, StandardCharsets.UTF_8);
        log.info("Created " + file.getFileName() + " (library download settings)");
      }
    } catch (IOException e) {
      throw new LibraryLoadException("cannot read or create " + file + ": " + e, e);
    }
    return parse(
        value(REPOSITORIES, properties, systemProperties, Repository.MAVEN_CENTRAL),
        value(DOWNLOAD, properties, systemProperties, "true"));
  }

  private static String value(String key, Properties file, Properties system, String fallback) {
    String fromSystem = system.getProperty(SYSTEM_PROPERTY_PREFIX + key);
    if (fromSystem != null) {
      return fromSystem;
    }
    return file.getProperty(key, fallback);
  }

  static LoaderSettings parse(String repositories, String download) throws LibraryLoadException {
    List<Repository> parsed = new ArrayList<>();
    for (String address : repositories.split(",")) {
      if (!address.isBlank()) {
        try {
          parsed.add(Repository.parse(address));
        } catch (LibraryLoadException e) {
          throw new LibraryLoadException(FILE_NAME + ": " + e.getMessage());
        }
      }
    }
    if (parsed.isEmpty()) {
      throw new LibraryLoadException(FILE_NAME + ": no repository in '" + REPOSITORIES + "'");
    }
    boolean downloadEnabled =
        switch (download.trim().toLowerCase(Locale.ROOT)) {
          case "true" -> true;
          case "false" -> false;
          default ->
              throw new LibraryLoadException(
                  FILE_NAME + ": '" + DOWNLOAD + "' must be true or false, not '" + download + "'");
        };
    return new LoaderSettings(List.copyOf(parsed), downloadEnabled);
  }
}

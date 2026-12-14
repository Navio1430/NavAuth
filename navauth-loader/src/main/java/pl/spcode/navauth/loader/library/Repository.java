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

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/** A Maven repository NavAuth downloads from: an {@code https://} address without credentials. */
public record Repository(URI base) {

  public static final String MAVEN_CENTRAL = "https://repo.maven.apache.org/maven2/";

  /**
   * @throws LibraryLoadException for anything but an {@code https://} address with a host, or an
   *     address with credentials, a query or a fragment
   */
  public static Repository parse(String text) throws LibraryLoadException {
    URI uri;
    try {
      uri = new URI(text.trim());
    } catch (URISyntaxException e) {
      throw new LibraryLoadException("repository address is not valid: " + mask(text));
    }
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    if (!scheme.equals("https")) {
      throw new LibraryLoadException(
          "repository " + mask(text) + " refused: only https:// addresses are allowed");
    }
    if (uri.getRawUserInfo() != null) {
      throw new LibraryLoadException(
          "repository "
              + mask(text)
              + " refused: credentials in repository addresses are not"
              + " supported");
    }
    if (uri.getHost() == null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
      throw new LibraryLoadException(
          "repository " + mask(text) + " refused: it needs a host and no ? or # part");
    }
    String normalized = uri.toString();
    return new Repository(URI.create(normalized.endsWith("/") ? normalized : normalized + "/"));
  }

  public URI resolve(String repositoryPath) {
    return base.resolve(repositoryPath);
  }

  /** The address for logs: never with credentials. */
  public String display() {
    return mask(base.toString());
  }

  /** Replaces {@code user:password@} in an address by {@code ***@}. */
  public static String mask(String address) {
    int scheme = address.indexOf("://");
    int start = scheme < 0 ? 0 : scheme + 3;
    int end = address.length();
    for (char stop : new char[] {'/', '?', '#'}) {
      int index = address.indexOf(stop, start);
      if (index >= 0 && index < end) {
        end = index;
      }
    }
    int at = address.lastIndexOf('@', end - 1);
    if (at < start) {
      return address;
    }
    return address.substring(0, start) + "***" + address.substring(at);
  }
}

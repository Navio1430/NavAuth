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

/**
 * One library file pinned at build time.
 *
 * @param id {@code group:name:version}
 * @param path the file's path in a Maven repository, also its path under {@code libraries/}
 * @param size the file's size in bytes
 * @param sha256 the file's SHA-256 (lower-case hex)
 * @param relocatedFile the relocated copy's file name under {@code libraries/relocated/}, or {@code
 *     null} for a file that is not relocated (the relocator's own ASM jars)
 * @param relocatedDigest {@link Digests#jarContentDigest} of the relocated copy, or {@code null}
 */
public record Library(
    String id,
    String path,
    long size,
    String sha256,
    String relocatedFile,
    String relocatedDigest) {

  public String fileName() {
    return path.substring(path.lastIndexOf('/') + 1);
  }
}

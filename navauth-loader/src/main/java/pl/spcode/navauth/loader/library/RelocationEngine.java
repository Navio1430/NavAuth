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
import java.nio.file.Path;
import java.util.List;

/** Relocates library jars; may be used from several threads at once. */
public interface RelocationEngine extends AutoCloseable {

  void relocate(Path input, Path output) throws IOException;

  @Override
  void close() throws IOException;

  /** Opens an engine on the verified relocator jars (ASM). */
  interface Factory {
    RelocationEngine open(List<Path> relocatorJars) throws IOException;
  }
}

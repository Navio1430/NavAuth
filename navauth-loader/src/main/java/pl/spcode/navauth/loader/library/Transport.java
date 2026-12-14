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
import java.io.InputStream;
import java.net.URI;

/** Opens a file in a repository. The caller checks everything it reads. */
public interface Transport {

  /**
   * @return the body of a successful answer
   * @throws IOException for any other answer, a timeout or a network error; the message says which
   */
  InputStream open(URI uri) throws IOException;
}

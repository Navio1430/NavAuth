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

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.Remapper;

/** Maps class names and string constants; remembers whether anything changed. */
final class RelocatingRemapper extends Remapper {

  private final Relocators relocators;
  private boolean modified;

  RelocatingRemapper(Relocators relocators) {
    super(Opcodes.ASM9);
    this.relocators = relocators;
  }

  boolean isModified() {
    return modified;
  }

  @Override
  public Object mapValue(Object value) {
    if (value instanceof String string) {
      return mapName(string);
    }
    return super.mapValue(value);
  }

  @Override
  public String map(String internalName) {
    return mapName(internalName);
  }

  private String mapName(String name) {
    String mapped = relocators.mapName(name);
    if (!mapped.equals(name)) {
      modified = true;
    }
    return mapped;
  }
}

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

import java.util.ArrayList;
import java.util.List;
import java.util.StringTokenizer;

/**
 * The include and exclude matching of the build's relocation rules (Ant-style paths with {@code /},
 * case-sensitive, {@code %regex[...]} and {@code %ant[...]} prefixes), so a rule matches here
 * exactly the names it matched when the full jar was built.
 */
final class PathMatcher {

  private static final String REGEX_PREFIX = "%regex[";
  private static final String ANT_PREFIX = "%ant[";
  private static final String SUFFIX = "]";

  private PathMatcher() {}

  static boolean matchPath(String pattern, String str) {
    if (pattern.length() > REGEX_PREFIX.length() + SUFFIX.length()
        && pattern.startsWith(REGEX_PREFIX)
        && pattern.endsWith(SUFFIX)) {
      return str.matches(
          pattern.substring(REGEX_PREFIX.length(), pattern.length() - SUFFIX.length()));
    }
    String localPattern =
        pattern.length() > ANT_PREFIX.length() + SUFFIX.length()
                && pattern.startsWith(ANT_PREFIX)
                && pattern.endsWith(SUFFIX)
            ? pattern.substring(ANT_PREFIX.length(), pattern.length() - SUFFIX.length())
            : pattern;
    String path = str.replace("\\", "/");
    String pat = localPattern.replace("\\", "/");
    if (path.startsWith("/") != pat.startsWith("/")) {
      return false;
    }
    return matchAntPathPattern(tokenize(pat), tokenize(path));
  }

  private static String[] tokenize(String path) {
    List<String> tokens = new ArrayList<>();
    StringTokenizer tokenizer = new StringTokenizer(path, "/");
    while (tokenizer.hasMoreTokens()) {
      tokens.add(tokenizer.nextToken());
    }
    return tokens.toArray(new String[0]);
  }

  private static boolean matchAntPathPattern(String[] patDirs, String[] strDirs) {
    int patIdxStart = 0;
    int patIdxEnd = patDirs.length - 1;
    int strIdxStart = 0;
    int strIdxEnd = strDirs.length - 1;

    while (patIdxStart <= patIdxEnd && strIdxStart <= strIdxEnd) {
      String patDir = patDirs[patIdxStart];
      if (patDir.equals("**")) {
        break;
      }
      if (!match(patDir, strDirs[strIdxStart])) {
        return false;
      }
      patIdxStart++;
      strIdxStart++;
    }
    if (strIdxStart > strIdxEnd) {
      return onlyDoubleStars(patDirs, patIdxStart, patIdxEnd);
    } else if (patIdxStart > patIdxEnd) {
      return false;
    }

    while (patIdxStart <= patIdxEnd && strIdxStart <= strIdxEnd) {
      String patDir = patDirs[patIdxEnd];
      if (patDir.equals("**")) {
        break;
      }
      if (!match(patDir, strDirs[strIdxEnd])) {
        return false;
      }
      patIdxEnd--;
      strIdxEnd--;
    }
    if (strIdxStart > strIdxEnd) {
      return onlyDoubleStars(patDirs, patIdxStart, patIdxEnd);
    }

    while (patIdxStart != patIdxEnd && strIdxStart <= strIdxEnd) {
      int patIdxTmp = -1;
      for (int i = patIdxStart + 1; i <= patIdxEnd; i++) {
        if (patDirs[i].equals("**")) {
          patIdxTmp = i;
          break;
        }
      }
      if (patIdxTmp == patIdxStart + 1) {
        patIdxStart++;
        continue;
      }
      int patLength = patIdxTmp - patIdxStart - 1;
      int strLength = strIdxEnd - strIdxStart + 1;
      int foundIdx = -1;
      strLoop:
      for (int i = 0; i <= strLength - patLength; i++) {
        for (int j = 0; j < patLength; j++) {
          if (!match(patDirs[patIdxStart + j + 1], strDirs[strIdxStart + i + j])) {
            continue strLoop;
          }
        }
        foundIdx = strIdxStart + i;
        break;
      }
      if (foundIdx == -1) {
        return false;
      }
      patIdxStart = patIdxTmp;
      strIdxStart = foundIdx + patLength;
    }
    return onlyDoubleStars(patDirs, patIdxStart, patIdxEnd);
  }

  private static boolean onlyDoubleStars(String[] patDirs, int from, int to) {
    for (int i = from; i <= to; i++) {
      if (!patDirs[i].equals("**")) {
        return false;
      }
    }
    return true;
  }

  /** {@code *} is zero or more characters, {@code ?} exactly one. */
  static boolean match(String pattern, String str) {
    char[] patArr = pattern.toCharArray();
    char[] strArr = str.toCharArray();
    int patIdxStart = 0;
    int patIdxEnd = patArr.length - 1;
    int strIdxStart = 0;
    int strIdxEnd = strArr.length - 1;
    char ch;

    if (pattern.indexOf('*') < 0) {
      if (patIdxEnd != strIdxEnd) {
        return false;
      }
      for (int i = 0; i <= patIdxEnd; i++) {
        ch = patArr[i];
        if (ch != '?' && ch != strArr[i]) {
          return false;
        }
      }
      return true;
    }
    if (patIdxEnd == 0) {
      return true;
    }

    while ((ch = patArr[patIdxStart]) != '*' && strIdxStart <= strIdxEnd) {
      if (ch != '?' && ch != strArr[strIdxStart]) {
        return false;
      }
      patIdxStart++;
      strIdxStart++;
    }
    if (strIdxStart > strIdxEnd) {
      return onlyStars(patArr, patIdxStart, patIdxEnd);
    }

    while ((ch = patArr[patIdxEnd]) != '*' && strIdxStart <= strIdxEnd) {
      if (ch != '?' && ch != strArr[strIdxEnd]) {
        return false;
      }
      patIdxEnd--;
      strIdxEnd--;
    }
    if (strIdxStart > strIdxEnd) {
      return onlyStars(patArr, patIdxStart, patIdxEnd);
    }

    while (patIdxStart != patIdxEnd && strIdxStart <= strIdxEnd) {
      int patIdxTmp = -1;
      for (int i = patIdxStart + 1; i <= patIdxEnd; i++) {
        if (patArr[i] == '*') {
          patIdxTmp = i;
          break;
        }
      }
      if (patIdxTmp == patIdxStart + 1) {
        patIdxStart++;
        continue;
      }
      int patLength = patIdxTmp - patIdxStart - 1;
      int strLength = strIdxEnd - strIdxStart + 1;
      int foundIdx = -1;
      strLoop:
      for (int i = 0; i <= strLength - patLength; i++) {
        for (int j = 0; j < patLength; j++) {
          ch = patArr[patIdxStart + j + 1];
          if (ch != '?' && ch != strArr[strIdxStart + i + j]) {
            continue strLoop;
          }
        }
        foundIdx = strIdxStart + i;
        break;
      }
      if (foundIdx == -1) {
        return false;
      }
      patIdxStart = patIdxTmp;
      strIdxStart = foundIdx + patLength;
    }
    return onlyStars(patArr, patIdxStart, patIdxEnd);
  }

  private static boolean onlyStars(char[] patArr, int from, int to) {
    for (int i = from; i <= to; i++) {
      if (patArr[i] != '*') {
        return false;
      }
    }
    return true;
  }
}

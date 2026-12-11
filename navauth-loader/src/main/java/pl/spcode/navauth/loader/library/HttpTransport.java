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
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLConnection;
import java.time.Duration;

/**
 * Downloads with the JDK's HTTP client. The read timeout applies to every read, so a repository
 * that stops sending is given up after it. Redirects are followed only to the same protocol, so an
 * {@code https://} download never continues over {@code http://}. The JVM's proxy settings ({@code
 * -Dhttps.proxyHost}) apply.
 */
public final class HttpTransport implements Transport {

  private final String userAgent;
  private final Duration connectTimeout;
  private final Duration readTimeout;

  public HttpTransport(String userAgent, Duration connectTimeout, Duration readTimeout) {
    this.userAgent = userAgent;
    this.connectTimeout = connectTimeout;
    this.readTimeout = readTimeout;
  }

  @Override
  public InputStream open(URI uri) throws IOException {
    URLConnection connection = uri.toURL().openConnection();
    if (!(connection instanceof HttpURLConnection http)) {
      throw new IOException("not an HTTP address");
    }
    http.setConnectTimeout((int) connectTimeout.toMillis());
    http.setReadTimeout((int) readTimeout.toMillis());
    http.setInstanceFollowRedirects(true);
    http.setUseCaches(false);
    http.setRequestProperty("User-Agent", userAgent);
    try {
      int status = http.getResponseCode();
      if (status != HttpURLConnection.HTTP_OK) {
        throw new IOException("HTTP " + status);
      }
      if (!http.getURL().getProtocol().equalsIgnoreCase(uri.getScheme())) {
        throw new IOException("redirected to another protocol");
      }
      return http.getInputStream();
    } catch (IOException e) {
      http.disconnect();
      throw e;
    }
  }
}

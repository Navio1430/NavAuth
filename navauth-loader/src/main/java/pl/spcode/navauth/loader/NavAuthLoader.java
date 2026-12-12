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

package pl.spcode.navauth.loader;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;
import pl.spcode.navauth.loader.library.HttpTransport;
import pl.spcode.navauth.loader.library.IsolatedRelocationEngine;
import pl.spcode.navauth.loader.library.LibraryLoadException;
import pl.spcode.navauth.loader.library.LibraryLoader;
import pl.spcode.navauth.loader.library.LibraryManifest;
import pl.spcode.navauth.loader.library.LoaderLog;
import pl.spcode.navauth.loader.library.LoaderSettings;

/**
 * The main class of the standard jar ({@code velocity-plugin.json} of the standard jar names it;
 * the fat jar starts NavAuth directly). Its constructor makes the libraries ready, adds them to
 * NavAuth's class loader and creates NavAuth's real plugin class through Velocity's injector;
 * Velocity's lifecycle events are forwarded to it.
 *
 * <p>When the libraries cannot be loaded, NavAuth stays disabled, the proxy keeps running and every
 * login is refused ({@link LoginRefusal}): a proxy without NavAuth's listeners would let everyone
 * in unauthenticated.
 */
public final class NavAuthLoader {

  static final String LIBRARIES_JSON = "/META-INF/navauth/libraries.json";

  private final ProxyServer proxy;
  private final Logger logger;
  private final Object delegate;

  @Inject
  public NavAuthLoader(
      ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory, Injector injector) {
    this.proxy = proxy;
    this.logger = logger;
    Object started = null;
    try {
      started = start(dataDirectory, injector);
    } catch (LibraryLoadException e) {
      logFailure(e.getMessage(), null);
    } catch (Throwable e) {
      logFailure(e.toString(), e);
    }
    this.delegate = started;
  }

  private Object start(Path dataDirectory, Injector injector) throws Exception {
    LoaderLog log = new Slf4jLog(logger);
    LibraryManifest manifest;
    try (InputStream in = NavAuthLoader.class.getResourceAsStream(LIBRARIES_JSON)) {
      if (in == null) {
        throw new LibraryLoadException("this jar has no library list (" + LIBRARIES_JSON + ")");
      }
      manifest = LibraryManifest.read(in);
    }
    LoaderSettings settings =
        LoaderSettings.load(
            dataDirectory.resolve(LoaderSettings.FILE_NAME), System.getProperties(), log);
    HttpTransport transport =
        new HttpTransport(
            "NavAuth/" + manifest.version() + " (+https://github.com/Navio1430/NavAuth)",
            Duration.ofSeconds(10),
            Duration.ofSeconds(30));
    URL loaderJar = NavAuthLoader.class.getProtectionDomain().getCodeSource().getLocation();
    List<Path> jars =
        new LibraryLoader(
                manifest,
                dataDirectory.resolve("libraries"),
                settings,
                transport,
                relocatorJars ->
                    new IsolatedRelocationEngine(relocatorJars, loaderJar, manifest.rules()),
                log)
            .load();

    ClassLoader pluginClassLoader = NavAuthLoader.class.getClassLoader();
    PluginClasspath.addAll(pluginClassLoader, jars);
    Class<?> mainClass = Class.forName(manifest.mainClass(), true, pluginClassLoader);
    return injector.getInstance(mainClass);
  }

  private void logFailure(String reason, Throwable unexpected) {
    String message =
        "NavAuth could not load its libraries and is disabled. Every login is refused until this"
            + " is fixed.\n"
            + reason
            + "\nCheck the network and plugins/navauth/"
            + LoaderSettings.FILE_NAME
            + ", then restart. The fat NavAuth jar (navauth-velocity-<version>-fat.jar) needs no downloads.";
    if (unexpected == null) {
      logger.error(message);
    } else {
      logger.error(message, unexpected);
    }
  }

  @Subscribe
  public void onProxyInitialize(ProxyInitializeEvent event) {
    if (delegate == null || !forward(event)) {
      refuseLogins();
    }
  }

  @Subscribe
  public void onProxyShutdown(ProxyShutdownEvent event) {
    if (delegate != null) {
      forward(event);
    }
  }

  /** Calls NavAuth's own {@code @Subscribe} methods for this event. */
  private boolean forward(Object event) {
    boolean ok = true;
    for (Method method : delegate.getClass().getMethods()) {
      if (method.isAnnotationPresent(Subscribe.class)
          && method.getParameterCount() == 1
          && method.getParameterTypes()[0].isInstance(event)) {
        try {
          method.invoke(delegate, event);
        } catch (InvocationTargetException e) {
          logger.error("NavAuth failed to handle {}", event, e.getCause());
          ok = false;
        } catch (IllegalAccessException e) {
          logger.error("NavAuth failed to handle {}", event, e);
          ok = false;
        }
      }
    }
    return ok;
  }

  private void refuseLogins() {
    try {
      proxy.getEventManager().register(this, new LoginRefusal());
      logger.error("NavAuth is not running: every login is refused.");
    } catch (RuntimeException e) {
      logger.error("NavAuth cannot refuse logins, shutting down the server", e);
      proxy.shutdown(Component.text("NavAuth initialization failure"));
    }
  }

  private record Slf4jLog(Logger logger) implements LoaderLog {
    @Override
    public void info(String message) {
      logger.info(message);
    }

    @Override
    public void warn(String message) {
      logger.warn(message);
    }
  }
}

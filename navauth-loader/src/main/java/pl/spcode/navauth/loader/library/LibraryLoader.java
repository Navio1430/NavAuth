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
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Makes the libraries of the standard jar ready in {@code plugins/navauth/libraries/}:
 *
 * <ol>
 *   <li>every library file is checked against the SHA-256 and size pinned at build time, on every
 *       start; a missing or damaged one is downloaded from the repositories in order (a download is
 *       checked before it replaces anything, a mismatch tries the next repository);
 *   <li>every relocated copy in {@code relocated/} is checked against the digest pinned at build
 *       time; a missing or damaged one is relocated again from the verified library file;
 *   <li>the relocated copies are returned in class path order.
 * </ol>
 *
 * Nothing is ever used without a match. Repository checksum files are never read.
 */
public final class LibraryLoader {

  static final String TEMP_SUFFIX = ".navauth-tmp";
  static final String RELOCATED_DIR = "relocated";
  private static final int BUFFER = 64 * 1024;

  private final LibraryManifest manifest;
  private final Path directory;
  private final LoaderSettings settings;
  private final Transport transport;
  private final RelocationEngine.Factory engines;
  private final LoaderLog log;
  private final int threads;

  public LibraryLoader(
      LibraryManifest manifest,
      Path directory,
      LoaderSettings settings,
      Transport transport,
      RelocationEngine.Factory engines,
      LoaderLog log) {
    this.manifest = manifest;
    this.directory = directory;
    this.settings = settings;
    this.transport = transport;
    this.engines = engines;
    this.log = log;
    this.threads = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
  }

  public List<Path> load() throws LibraryLoadException {
    long start = System.nanoTime();
    ExecutorService pool =
        Executors.newFixedThreadPool(
            threads,
            runnable -> {
              Thread thread = new Thread(runnable, "NavAuth libraries");
              thread.setDaemon(true);
              return thread;
            });
    try {
      Files.createDirectories(directory.resolve(RELOCATED_DIR));
      deleteTemporaryFiles();

      List<Library> libraries = manifest.libraries();
      List<Boolean> originalsOk = parallel(pool, libraries, this::isOriginalValid);
      List<Boolean> relocatedOk = parallel(pool, libraries, this::isRelocatedValid);

      List<Library> missing = new ArrayList<>();
      List<Library> toRelocate = new ArrayList<>();
      for (int i = 0; i < libraries.size(); i++) {
        if (!originalsOk.get(i)) {
          missing.add(libraries.get(i));
        }
        if (!relocatedOk.get(i)) {
          toRelocate.add(libraries.get(i));
        }
      }
      download(pool, missing, "libraries");
      relocate(pool, toRelocate);
      reportUnusedFiles();

      long size = libraries.stream().mapToLong(Library::size).sum();
      log.info(
          "Libraries ready: "
              + libraries.size()
              + " files ("
              + megabytes(size)
              + ") verified in "
              + seconds(System.nanoTime() - start));
      List<Path> classpath = new ArrayList<>();
      for (Library library : libraries) {
        classpath.add(relocatedPath(library));
      }
      return classpath;
    } catch (IOException e) {
      throw new LibraryLoadException("cannot use " + directory + ": " + e, e);
    } finally {
      pool.shutdownNow();
    }
  }

  // ---- checks

  private boolean isOriginalValid(Library library) throws IOException {
    Path file = originalPath(library);
    if (!Files.isRegularFile(file)) {
      return false;
    }
    long size = Files.size(file);
    String sha256 = size == library.size() ? Digests.fileSha256(file) : null;
    if (library.sha256().equals(sha256)) {
      return true;
    }
    log.warn(
        library.fileName()
            + ": checksum mismatch on disk, it is not used (expected SHA-256 "
            + library.sha256()
            + ", "
            + (sha256 == null ? "size " + size + " bytes instead of " + library.size() : sha256)
            + ")");
    return false;
  }

  private boolean isRelocatedValid(Library library) {
    Path file = relocatedPath(library);
    if (!Files.isRegularFile(file)) {
      return false;
    }
    try {
      if (library.relocatedDigest().equals(Digests.jarContentDigest(file))) {
        return true;
      }
    } catch (IOException e) {
      // a damaged zip: relocated again below
    }
    log.warn(relocatedFileLabel(library) + " does not match, it is prepared again");
    return false;
  }

  // ---- downloads

  private void download(ExecutorService pool, List<Library> libraries, String what)
      throws LibraryLoadException {
    if (libraries.isEmpty()) {
      return;
    }
    if (!settings.download()) {
      throw new LibraryLoadException(
          files(libraries.size())
              + " missing or not matching, and downloads are off ("
              + LoaderSettings.DOWNLOAD
              + "=false in "
              + LoaderSettings.FILE_NAME
              + "). Put the files into "
              + directory
              + " (same paths as in a Maven repository) or allow downloads. Missing: "
              + describe(libraries));
    }
    long total = libraries.stream().mapToLong(Library::size).sum();
    List<String> repositories = settings.repositories().stream().map(Repository::display).toList();
    log.info(
        "Downloading "
            + what
            + ": "
            + files(libraries.size())
            + " ("
            + megabytes(total)
            + ") from "
            + String.join(", ", repositories)
            + " ...");
    long start = System.nanoTime();
    Progress progress = new Progress(total);
    List<String> failures = new ArrayList<>();
    for (String failure : parallel(pool, libraries, library -> downloadOne(library, progress))) {
      if (failure != null) {
        failures.add(failure);
      }
    }
    if (!failures.isEmpty()) {
      throw new LibraryLoadException(
          failures.size()
              + " of "
              + files(libraries.size())
              + " could not be downloaded:\n  - "
              + String.join("\n  - ", failures));
    }
    log.info("Downloaded " + files(libraries.size()) + " in " + seconds(System.nanoTime() - start));
  }

  /**
   * @return {@code null} on success, else what every repository answered
   */
  private String downloadOne(Library library, Progress progress) throws IOException {
    Path target = originalPath(library);
    Files.createDirectories(target.getParent());
    List<Repository> repositories = settings.repositories();
    List<String> attempts = new ArrayList<>();
    for (int i = 0; i < repositories.size(); i++) {
      Repository repository = repositories.get(i);
      Path temp = temporaryFile(target);
      AtomicLong received = new AtomicLong();
      try {
        fetch(repository, library, temp, received, progress);
        move(temp, target);
        return null;
      } catch (IOException e) {
        progress.add(-received.get());
        String reason = e.getMessage() == null ? e.toString() : e.getMessage();
        attempts.add(repository.display() + ": " + reason);
        log.warn(
            library.fileName()
                + " from "
                + repository.display()
                + ": "
                + reason
                + (i + 1 < repositories.size() ? "; trying the next repository" : ""));
      } finally {
        Files.deleteIfExists(temp);
      }
    }
    return library.fileName() + " (" + String.join("; ", attempts) + ")";
  }

  private void fetch(
      Repository repository, Library library, Path temp, AtomicLong received, Progress progress)
      throws IOException {
    MessageDigest digest = Digests.sha256();
    byte[] buffer = new byte[BUFFER];
    try (InputStream in = transport.open(repository.resolve(library.path()));
        OutputStream out = Files.newOutputStream(temp, StandardOpenOption.CREATE_NEW)) {
      int read;
      while ((read = in.read(buffer)) >= 0) {
        if (received.addAndGet(read) > library.size()) {
          throw new IOException("larger than the expected " + library.size() + " bytes, not used");
        }
        digest.update(buffer, 0, read);
        out.write(buffer, 0, read);
        progress.add(read);
      }
    }
    if (received.get() != library.size()) {
      throw new IOException(
          "incomplete download: " + received.get() + " of " + library.size() + " bytes, not used");
    }
    String actual = Digests.hex(digest.digest());
    if (!actual.equals(library.sha256())) {
      throw new IOException(
          "checksum mismatch, not used (expected SHA-256 "
              + library.sha256()
              + ", got "
              + actual
              + ")");
    }
  }

  // ---- relocation

  private void relocate(ExecutorService pool, List<Library> libraries) throws LibraryLoadException {
    if (libraries.isEmpty()) {
      return;
    }
    List<Library> relocator = manifest.relocator();
    List<Library> missingTools = new ArrayList<>();
    for (Library tool : relocator) {
      try {
        if (!isOriginalValid(tool)) {
          missingTools.add(tool);
        }
      } catch (IOException e) {
        throw new LibraryLoadException("cannot read " + originalPath(tool) + ": " + e, e);
      }
    }
    download(pool, missingTools, "relocation tools");

    log.info("Preparing " + files(libraries.size()) + " for this NavAuth version ...");
    long start = System.nanoTime();
    List<Path> toolJars = relocator.stream().map(this::originalPath).toList();
    try (RelocationEngine engine = engines.open(toolJars)) {
      parallel(
          pool,
          libraries,
          library -> {
            relocateOne(engine, library);
            return Boolean.TRUE;
          });
    } catch (IOException e) {
      throw new LibraryLoadException("cannot prepare the libraries: " + e.getMessage(), e);
    }
    log.info("Prepared in " + seconds(System.nanoTime() - start));
  }

  private void relocateOne(RelocationEngine engine, Library library) throws IOException {
    Path target = relocatedPath(library);
    Path temp = temporaryFile(target);
    try {
      engine.relocate(originalPath(library), temp);
      String digest = Digests.jarContentDigest(temp);
      if (!digest.equals(library.relocatedDigest())) {
        throw new IOException(
            relocatedFileLabel(library)
                + " differs from the build (expected digest "
                + library.relocatedDigest()
                + ", got "
                + digest
                + ")");
      }
      move(temp, target);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  // ---- files

  Path originalPath(Library library) {
    return directory.resolve(library.path());
  }

  Path relocatedPath(Library library) {
    return directory.resolve(RELOCATED_DIR).resolve(library.relocatedFile());
  }

  private String relocatedFileLabel(Library library) {
    return RELOCATED_DIR + "/" + library.relocatedFile();
  }

  private static Path temporaryFile(Path target) {
    return target.resolveSibling(
        target.getFileName() + "." + UUID.randomUUID().toString().substring(0, 8) + TEMP_SUFFIX);
  }

  private static void move(Path from, Path to) throws IOException {
    try {
      Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  /** Leftovers of an interrupted start. */
  private void deleteTemporaryFiles() throws IOException {
    List<Path> leftovers = new ArrayList<>();
    walkFiles(leftovers::add);
    for (Path file : leftovers) {
      if (file.getFileName().toString().endsWith(TEMP_SUFFIX)) {
        Files.deleteIfExists(file);
      }
    }
  }

  /**
   * Files of other NavAuth versions stay (another NavAuth on this disk may use them); their size is
   * logged.
   */
  private void reportUnusedFiles() throws IOException {
    Set<Path> used = new HashSet<>();
    for (Library library : manifest.libraries()) {
      used.add(originalPath(library).toAbsolutePath().normalize());
      used.add(relocatedPath(library).toAbsolutePath().normalize());
    }
    for (Library tool : manifest.relocator()) {
      used.add(originalPath(tool).toAbsolutePath().normalize());
    }
    AtomicInteger count = new AtomicInteger();
    AtomicLong size = new AtomicLong();
    walkFiles(
        file -> {
          if (!used.contains(file.toAbsolutePath().normalize())) {
            count.incrementAndGet();
            try {
              size.addAndGet(Files.size(file));
            } catch (IOException e) {
              // gone in the meantime
            }
          }
        });
    if (count.get() > 0) {
      log.info(
          (count.get() == 1 ? "1 file" : count.get() + " files")
              + " ("
              + megabytes(size.get())
              + ") in "
              + directory
              + " not used by this NavAuth version (kept: another NavAuth version may use them;"
              + " delete them if none does).");
    }
  }

  private void walkFiles(java.util.function.Consumer<Path> consumer) throws IOException {
    Files.walkFileTree(
        directory,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
            if (attributes.isRegularFile()) {
              consumer.accept(file);
            }
            return FileVisitResult.CONTINUE;
          }
        });
  }

  // ---- helpers

  private interface Task<R> {
    R run(Library library) throws IOException;
  }

  private <R> List<R> parallel(ExecutorService pool, List<Library> libraries, Task<R> task)
      throws LibraryLoadException {
    List<Future<R>> futures = new ArrayList<>();
    for (Library library : libraries) {
      futures.add(pool.submit(() -> task.run(library)));
    }
    List<R> results = new ArrayList<>();
    for (int i = 0; i < futures.size(); i++) {
      try {
        results.add(futures.get(i).get());
      } catch (ExecutionException e) {
        Throwable cause = e.getCause();
        throw new LibraryLoadException(
            libraries.get(i).fileName()
                + ": "
                + (cause.getMessage() == null ? cause.toString() : cause.getMessage()),
            cause);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new LibraryLoadException("interrupted", e);
      }
    }
    return results;
  }

  private static String describe(List<Library> libraries) {
    List<String> names = new ArrayList<>();
    for (Library library : libraries) {
      names.add(library.path());
    }
    return String.join(", ", names);
  }

  private static String files(int count) {
    return count == 1 ? "1 library file" : count + " library files";
  }

  static String megabytes(long bytes) {
    return String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0);
  }

  private static String seconds(long nanos) {
    return String.format(Locale.ROOT, "%.1f s", nanos / 1_000_000_000.0);
  }

  /** Logs the progress of a large download at every 25 %. */
  private final class Progress {
    private final long total;
    private long done;
    private int lastStep;

    Progress(long total) {
      this.total = Math.max(1, total);
      // a small download is over before a progress line helps
      this.lastStep = total < 10_000_000 ? 4 : 0;
    }

    synchronized void add(long bytes) {
      done += bytes;
      int step = (int) Math.min(4, done * 4 / total);
      if (step > lastStep) {
        lastStep = step;
        if (step < 4) {
          log.info(
              "Downloaded "
                  + step * 25
                  + " % ("
                  + megabytes(done)
                  + " of "
                  + megabytes(total)
                  + ")");
        }
      }
    }
  }
}

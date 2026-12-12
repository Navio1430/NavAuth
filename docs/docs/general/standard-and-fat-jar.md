# Standard and fat jar

Every release has two NavAuth jars. Both contain the same NavAuth and behave the same; they differ
only in where NavAuth's libraries (Kotlin, database drivers, Flyway, crypto…) come from.

| Jar | Size | Libraries |
| --- | --- | --- |
| `navauth-velocity-X.Y.Z.jar` (standard) | about 2 MB | downloaded once into `plugins/navauth/libraries/` |
| `navauth-velocity-X.Y.Z-fat.jar` (fat) | about 50 MB | inside the jar: needs no internet |

**Not sure? Take the standard jar.** It needs HTTPS access to Maven Central (or a mirror) on its
first start. Take the fat jar when the proxy has no internet access or may not download files.
Put exactly one of the two into `plugins/`.

Before 0.5.0 there was only one jar, `navauth-velocity-X.Y.Z.jar` with every library inside: that
jar is now called `navauth-velocity-X.Y.Z-fat.jar`.

## What the standard jar does

On the first start it downloads its libraries from Maven Central, checks every file and starts
NavAuth:

```
[navauth]: Created libraries.properties (library download settings)
[navauth]: Downloading libraries: 45 library files (54.0 MB) from https://repo.maven.apache.org/maven2/ ...
[navauth]: Downloaded 45 library files in 1.1 s
[navauth]: Downloading relocation tools: 3 library files (0.3 MB) from https://repo.maven.apache.org/maven2/ ...
[navauth]: Downloaded 3 library files in 0.0 s
[navauth]: Preparing 45 library files for this NavAuth version ...
[navauth]: Libraries ready: 45 files (54.0 MB) verified in 5.1 s
```

- **Every file is checked against a SHA-256 fingerprint built into the jar**, on every start,
  wherever it comes from. A file that does not match is never used: a damaged or changed file is
  downloaded again, and a download that does not match is thrown away.
- `plugins/navauth/libraries/` holds the files with the same paths as in a Maven repository (for
  example `org/postgresql/postgresql/42.7.13/postgresql-42.7.13.jar`). `relocated/` in it holds
  copies prepared for NavAuth (their package names changed as in the fat jar); they are checked on
  every start too and prepared again when they do not match.
- A restart downloads nothing; checking the files takes a fraction of a second.
- After an update only libraries whose version changed are downloaded. Files the new version no
  longer uses stay, because another NavAuth on the same disk may still use them; the log says how
  many there are and their size. Delete them, or the whole `libraries` folder, when nothing else
  uses them: the standard jar downloads what it needs again.
- A few libraries are not on Maven Central (the command framework, the config library, the
  message library); they stay inside the standard jar.

## When the libraries cannot be loaded

For example without internet, with a wrong mirror address, or with `download=false` and a missing
file. NavAuth stays off, the proxy keeps running, and **every player is refused** with:

> NavAuth could not start, so logins are refused. An administrator must check the proxy log.

The proxy log names each file, its expected and actual SHA-256 and what every repository answered.
Fix the cause and restart, or use the fat jar.

## `libraries.properties`

`plugins/navauth/libraries.properties` is created on the first start of the standard jar. The fat
jar ignores it.

```properties
# Maven repositories to download from, tried in order, separated by commas.
# Only https:// addresses, without a user name or password.
repositories=https://repo.maven.apache.org/maven2/
# false: never download; NavAuth only uses library files already in plugins/navauth/libraries/
download=true
```

| Key | Default | What it does |
| --- | --- | --- |
| `repositories` | `https://repo.maven.apache.org/maven2/` | Maven repositories (mirrors) tried in order. Only `https://`; an address with a user name or password, `?` or `#` is refused. |
| `download` | `true` | `false`: never download; only files already in the folder are used. |

A Java system property overrides a value of the file, for example in a container:

```sh
java -Dnavauth.libraries.repositories=https://mirror.example.com/maven2/ -Dnavauth.libraries.download=true -jar velocity.jar
```

**Mirrors** (a company proxy, a regional mirror) must have the same layout as Maven Central. The
SHA-256 check is the same whichever repository a file comes from, so a mirror cannot change what
NavAuth runs. Repositories that need a login are not supported.

## Without internet on the proxy

- Use the fat jar, or
- start the same standard jar version once on a machine with internet, copy its
  `plugins/navauth/libraries/` folder to the proxy and set `download=false`. The copied files are
  checked like downloaded ones.

## Switching between the jars

Stop the proxy, replace one jar with the other, start it. Accounts, passwords, 2FA secrets,
configs and the database stay as they are, in both directions.

## Privacy

Downloading reveals the proxy's IP address to the repository (Maven Central by default), as any
download does. NavAuth sends no player data; its requests carry the user agent
`NavAuth/<version>`.

## Other plugins

Plugins using the [NavAuth API](/developers/api/adding-the-api) work with both jars. In the standard jar the object
Velocity lists as NavAuth's plugin instance is the library loader, not NavAuth's main class: use
the API instead of the plugin instance.

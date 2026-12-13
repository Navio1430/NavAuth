# NavAuth

Premium auto-login and authentication plugin for **Velocity** (Kotlin, Java 25, Gradle). NavAuth
runs on live networks every day and stores real players' accounts, password hashes and 2FA secrets.
**Every change ships to servers that already hold data and configs from earlier releases.** That
rule comes before every other rule here.

## Start here: the agent wiki

[`agents/`](agents/README.md) describes what is where, how it works, the rules of each area and
its traps. **Read the page of the area you change before changing it, and update it in the same
change** (a feature still in progress waits for its retirement, see [Planning](#planning)). This
file keeps only what every session needs.

| Module | What it is |
| --- | --- |
| `navauth-api` | Public Java API for other plugins; a SemVer contract |
| `navauth-common` | Core: domain, services, persistence (Exposed + Flyway), crypto, Mojang API, migrators, configs |
| `navauth-velocity` | Velocity adapter: bootstrap, listeners, commands; builds the shaded jar (standard and fat) into `target/` |
| `navauth-loader` | Plain Java bootstrap of the standard jar: downloads and verifies the libraries ([standard-and-fat-jar.md](agents/standard-and-fat-jar.md)) |
| `integration/ajqueue`, `navauth-api-examples`, `navauth-docs-gen` | AjQueue integration, API example, generator of `docs/docs/generated/` |
| `docs/` | VitePress user docs |
| `agents/` | agent wiki · [`TESTING.md`](TESTING.md): edge case catalogue |

A developer may keep personal notes for agents in `AGENTS.local.md` (git-ignored; local tools and
test servers of that machine). Read it when it exists; never commit it or copy its contents into
committed files.

## Always

- **Upgrade safety:** an admin replaces the jar and restarts; without reading anything they keep
  every account, password, 2FA secret and setting. A change that cannot meet that is breaking: the
  owner decides, the version bumps, the changelog gets an *Upgrade notes* entry.
- **Database:** Flyway owns the schema; a schema change adds the same version to all five dialect
  directories; a released migration is never edited; never drop or rewrite data without the
  owner's decision; lookups tolerate duplicate rows. Details: [persistence.md](agents/persistence.md).
- **Identity:** a premium account belongs to its Mojang UUID, proven only by Mojang's session
  server during login; only online-mode connections complete a premium login; listeners fail
  closed. Details: [security.md](agents/security.md), [login-flow.md](agents/login-flow.md).
- **Never change how a user's UUID is derived**, and every password hash ever written keeps
  verifying.
- **Contracts admins and plugins rely on:** config keys (new keys default to the old behaviour,
  renames need a migration), command names, aliases and permission nodes, table and column names,
  `navauth-api`.
- **Never block Velocity's network threads** with database, HTTP or hashing work.
- **No per-player leaks:** state kept per player or connection is removed when they leave, or
  expires ([architecture.md](agents/architecture.md#rules)).
- **Privacy:** never log passwords, hashes, TOTP secrets or tokens; no IP addresses stored.
- **Security fixes are described without details** in the changelog, commits, docs and tests;
  push and release together ([security.md](agents/security.md)).

## Build and test

- `./gradlew build` (everything), `./gradlew formatAll` before every commit.
- `./gradlew :navauth-common:test` runs on H2, SQLite, MySQL, MariaDB and PostgreSQL (Docker classes
  skip without Docker); `./gradlew :navauth-velocity:test` covers the listeners.
- A change in behaviour adds its rows and tests to [`TESTING.md`](TESTING.md). It lists scenarios
  and how they are checked, never dates or results of a particular playtest. A new migration gets
  an upgrade test from the previous schema with data. A change to dependencies, shading or startup
  order is proven by starting the shaded jar on a real Velocity.
- `./gradlew :navauth-velocity:shadowJar` → `target/` (the `-fat` jar; `standardJar` adds the standard
  jar without suffix);
  `./gradlew :navauth-docs-gen:generate` after changing commands, events or migration origins.

## Docs last, then a check

Docs drift when they are written while the code still changes. Every task that changes code ends
in this order:

1. **Code and tests only** while building: no `docs/docs/`, `agents/`, `CHANGELOG.md` or
   `TESTING.md` edits yet (a note of what they will need is fine).
2. **Docs from the final diff:** once the code is done and the tests pass, read the whole
   `git diff` (and the commits of the task) and only then update `docs/docs/`, `agents/`,
   `CHANGELOG.md`, `TESTING.md` and generated docs. Search them for every removed or renamed
   name (classes, functions, commands, permissions, config keys, messages).
3. **Independent check before the commit:** a read-only agent that did not write the change gets
   the diff and the changed doc pages, compares every claim with the code and lists mismatches
   and stale references. Fix them, then commit. The task is not done before steps 2 and 3 ran.

## Git, versions, changelog

- Each release is developed on a branch named after the version (`0.4.0`). Agents never commit to
  `main`, never merge, never force-push, never push unless asked, and commit only when asked.
- One version for all modules in the root `build.gradle.kts`; patch = fix, minor = new capability
  or an automatic schema/config migration, major = breaking.
- Every change adds to `CHANGELOG.md` in the same commit ([build-and-release.md](agents/build-and-release.md)
  lists the sections), except for a feature still in progress: its entry waits for its retirement
  ([Planning](#planning)).

## Code and docs

- Kotlin (`navauth-api` stays Java-friendly); Exposed DSL only; directory path = package name;
  every new source file starts with the AGPL header of the existing files.
- Code, configs, docs, PRDs and the wiki are English. No names of other projects, networks or test
  tooling anywhere in this repository.
- User-facing behaviour is documented in `docs/docs/` in the same change ([docs-site.md](agents/docs-site.md)),
  except for a feature still in progress: its docs wait for its retirement ([Planning](#planning)).

## Planning

Features are planned in `roadmap/<feature>/PRD.md`, a local folder ignored by git. Nothing
committed (code, wiki, `TESTING.md`, docs, changelog) links to or names a PRD: the wiki describes
what exists, not what is planned. Every PRD starts with *In plain words* (a few sentences a player
or admin understands, with an example, no class names), has an *Upgrade safety* section and marks
the owner's decisions with ⛔. An approved PRD is sliced into `NN-<slug>.md` files next to it.

**While a feature is not done, nothing is written to the docs about it:** no `agents/` page, no
`docs/docs/` page, no `CHANGELOG.md` entry, even when a slice is finished and committed. Its code
and tests land slice by slice, with their `TESTING.md` rows where a slice adds tests; what the docs
and the changelog need waits in the PRD and its slices until the feature is retired.

**Retiring a feature** (once every slice is done), in one change:

1. Analyse the feature: read its PRD and slices, and every file the feature changed (`git log` /
   `git diff` of its commits), and compare what was built with what was planned.
2. Write what now exists: how it works, its rules and traps to `agents/` (new page or the page of
   its area, plus the table in `agents/README.md`), its user-facing behaviour to `docs/docs/`, the
   whole feature as one entry to `CHANGELOG.md`, and to `TESTING.md` only the cases the slices did
   not add yet.
3. Delete the done slices and the PRD, then the feature's folder; drop it from `roadmap/README.md`.
   Open points that no page covers go to `roadmap/README.md` as leftovers.

## Reference skills

- `.opencode/skills/kotlin-exposed-patterns/` — Exposed DSL patterns.

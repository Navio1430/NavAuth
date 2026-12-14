# Docs site

The user documentation is a VitePress site in `docs/`, published to GitHub Pages under
`/NavAuth/docs` by `deploy-docs.yml`. It is written for server admins and plugin developers;
agent-facing knowledge lives in this wiki instead.

## Where it lives

| Path | What |
| --- | --- |
| `docs/docs/.vitepress/config.mts` | site config; the sidebar is built from the files by `vitepress-sidebar` (titles from the first heading, `generated/` excluded) |
| `docs/docs/index.md`, `navauth-release.md`, `setup.md`, `requirements.md`, `offer.md` | landing, release status, setup, requirements, comparison with other plugins |
| `docs/docs/general/` | commands overview, 2FA, offline encryption, user lookup, database, standard and fat jar |
| `docs/docs/configuration/` | config topics (the config files and their update, multification, premium name lookups, passwords and hashing, caching and Redis) |
| `docs/docs/migration/` | migration from other plugins, database type migration |
| `docs/docs/developers/api/` | API: adding the dependency, events, pre-auth hold (with a flow chart) |
| `docs/docs/developers/velocity/` | Velocity events NavAuth listens to |
| `docs/docs/integrations/` | AjQueue |
| `docs/docs/generated/` | **generated, do not edit by hand**: `velocity-commands.md`, `events-table.md`, `migrated-plugin-types.md` |
| `docs/docs/public/` | images (`lookup/profile.webp`, logos) |
| `navauth-docs-gen/` | generators for `generated/` (`CommandsGenerator` reads `@Command`, `@Execute`, `@Permission`, `@Description`; class and method permissions are both listed because both are required) |
| `docs/package.json` | VitePress, `vitepress-plugin-mermaid` + `mermaid` and pnpm versions (`pnpm docs:dev`, `pnpm docs:build`) |

## Rules

- User-facing behaviour, commands, permissions and config keys are documented in `docs/docs/` in the
  same change as the code; a feature still in progress is documented when it is retired
  ([AGENTS.md → Planning](../AGENTS.md#planning)).
- Regenerate `docs/docs/generated/` (`./gradlew :navauth-docs-gen:generate`) after changing
  commands, their descriptions or permissions, events or migration origins.
- A new page appears in the sidebar by itself; its first heading is its title. `vitepress-sidebar`
  turns hyphens in titles into spaces, so a heading with a hyphen shows without it.
- `%NAVAUTH_VERSION%` anywhere in a page, code blocks included, becomes the `version` of the root
  `build.gradle.kts` whenever VitePress builds or serves the docs (`config.mts`). Use it instead of writing a version by hand.
- Diagrams are ` ```mermaid ` code blocks (`withMermaid` in `config.mts`), not images: they follow
  the light and dark theme and stay editable as text. Keep `'mermaid'` in
  `vite.optimizeDeps.include`: pnpm does not hoist mermaid's CommonJS dependencies (`dayjs`,
  `fastdom`), and without pre-bundling the browser fails to import them (no page renders) and
  `docs:build` fails to resolve `vue/server-renderer`.
- Keep `README.md` (repository root) feature lists in step with what the plugin does.
- No security exploit details in user docs ([security.md](security.md)).
- English.
- **Write for players and admins, not developers:** plain words, short sentences, no internals
  (encodings, packet or class names) unless an admin needs them to act. No `;` in ordinary
  sentences: use two sentences or "and"/"but". Code and YAML examples are exempt.

## Related

[commands-and-permissions.md](commands-and-permissions.md) · [api-and-events.md](api-and-events.md) ·
[build-and-release.md](build-and-release.md)

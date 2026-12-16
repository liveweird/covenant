# E2E (Playwright, blackbox)

Browser end-to-end tests that treat the app as a **blackbox**: they drive a real Chromium against
the whole stack (SPA + server + Flyway + Postgres) served single-origin at `http://localhost:8082`
by `docker compose`. This package is fully isolated from `web/` — it imports none of the app source
and only speaks HTTP/DOM.

## Run

```bash
cd e2e
npm install
npm run install:browsers      # one-time: download Chromium
npm test                      # reuses or starts the stack, runs specs, leaves the stack intact
```

- `global-setup.ts` starts `docker compose up -d --build` and waits for `:8082` — **unless a stack
  is already running there**, which it reuses (fast local iteration: keep `docker compose up` or a
  local `WEB_STATIC_DIR=… ./gradlew :server:run` going and just run `npm test`).
  Setup never tears down services or volumes, including after a failed start or test run. Tests
  clean up only the records they own; existing demo data stays intact.
- Docker is needed only when starting the default stack. `E2E_BASE_URL` can target an already
  running stack; an unavailable custom URL fails without starting the default Compose project.
  (8082, not 8080/8081 — probing those could reuse a running Lettuce or Toadie.)

Docker-free gates ride every spec change — run them before merging, like the web
package's lint/knip:

```bash
npm run typecheck             # tsc --noEmit — Playwright only TRANSPILES TS, it never checks it
npm run check:scenarios       # spec ↔ scenario parity: files exist, test() titles == headings
npm run test:setup            # stack reuse/start/failure paths preserve services and data
```

`check:scenarios` enforces the same-commit rule below mechanically (both directions, orphan
files included); `accessibility.spec.ts` is its one registered skip — the parameterized-title
carve-out in [`scenarios/README.md`](scenarios/README.md).

### Optional Okta sign-in journeys

The SSO suite uses a disposable Compose project and a test-only identity provider. It does
not require an Okta account. Start it from the repository root with Compose 2.24.4 or newer.

```sh
docker compose -p covenant-sso -f docker-compose.yaml -f e2e/compose.sso.yaml up -d --build --wait
cd e2e
E2E_SSO=1 E2E_BASE_URL=http://localhost:18082 npx playwright test tests/sso.spec.ts
```

The overlay publishes the application at 18082 and the provider at 18092, on loopback.
Keep this overlay on a test stack. The stub accepts the email entered on its form and
issues real test-signed OIDC tokens. The ordinary suite skips these journeys unless
`E2E_SSO=1` is set. The nightly workflow runs them after the default suite.
To stop the dedicated stack, run the same Compose command from the
repository root with `down` in place of `up -d --build --wait`.

## Parallel execution

The `toadie-usage` journey owns a separate connection and a host-run GraphQL fixture; it never
edits the live Toadie catalog or existing integration configuration. Compose reaches that fixture
through `host.docker.internal` (the Compose host-gateway mapping also supports Linux). For a
host-run Covenant server, set `E2E_UPSTREAM_HOST=127.0.0.1`. The fixture is closed after cleanup.

The suite runs on **4 workers by default** (`E2E_WORKERS` overrides; `E2E_WORKERS=1` restores
fully-serial behavior). The serial unit is the **spec file** (`fullyParallel: false` — a file's
tests may be order-dependent); different files run concurrently. That is only sound because
**every spec file owns its server-side state exclusively** — the standing rulebook, inherited
from Lettuce, that any new or edited spec must satisfy:

- Each spec's scenario file declares its **Owns** line (exclusive server-side state; "nothing —
  read-only" when applicable). Today: `auth` and `tutorials` are read-only; `changelog` owns
  device-local localStorage only; `accessibility` owns one API-seeded fixture contract with its
  domain/system/team (`e2e-axe-*`); `contracts` owns its throwaway domain/system/team/contract/user
  (`e2e-dom-*`/`e2e-sys-*`/`e2e-team-*`/`e2e-petstore-*`/`e2e-readonly-*`); `release-lines` owns its API-seeded `e2e-lines-*` contract, published versions and registries;
  `lifecycle-overview` owns its API-seeded three-major `e2e-overview-*` DRAFT contract hierarchy;
  `version-reviews` owns its `e2e-reviews-*` hierarchy/version and `e2e-reviewer-*` collaborator;
  `review-inbox` owns its `e2e-inbox-*` hierarchy/version, follower and review rounds;
  `lifecycle-plans` owns its API-seeded `e2e-lifecycle-*` contract hierarchy and a separate
  `e2e-lifecycle-toadie-*` connection to its own host-run fixture; `errors` owns its
  throwaway API-seeded domain/system/team/contract (`e2e-errors-*`); `environments` owns its
  throwaway domain/system/environment and user; `notifications` owns its throwaway
  domain/system/team/contract and follower; `tryit` owns its throwaway domain/system/environment/
  ODCS contract (`e2e-accounts-*`) and user; `infer` owns its throwaway domains/systems/teams, a
  PostgreSQL environment and the contracts each journey creates (`e2e-infer-*`); `users` owns its throwaway accounts; `teams` owns its throwaway teams (unique `e2e-team-*` names) and users; `registries` owns its throwaway domains/systems (`e2e-dom-*`/`e2e-sys-*`) and user; `i18n` owns its
  throwaway user (and ONLY that user's language — **seeded accounts must stay English**: every
  login applies the stored language to that session's UI, so a Polish seed admin would flip
  parallel specs mid-run); `session-cache` owns two throwaway users and mocks only its own
  browser's notification reads; `password-reset` owns its throwaway account (its reset requests use
  unique per-run emails against the in-memory per-email throttle, and both tests together stay
  under the per-IP 5/min reset bucket); `mfa` owns its throwaway accounts and toggles ONLY their
  MFA flags (the seed admin's MFA flag is never touched — enabling it would make every spec's
  login demand a code) — all deleted by their own spec.
- **Admin-curated registries are shared, append-only state.** Several specs create domains,
  systems, teams and environments concurrently (`contracts`, `registries`, `environments`,
  `notifications`, `tryit`, `accessibility`, `errors`), so a spec only ever appends and removes its OWN
  uniquely named `e2e-*` rows, never edits or deletes another's or a shared seed — and every list
  assertion is anchored on a name filter, never on an unfiltered total or row count (Toadie's
  dictionary and registry rulebook, applied verbatim).
- Seeded accounts are never mutated. The seed admin (`admin@covenant.local`) is a shared
  read-mostly actor: specs sign in as it but must not change its password, roles, or state — a
  future spec that needs a mutated account creates a throwaway.
- E2e-created entities carry a sweepable marker — every e2e-created entity's name and
  every e2e-created user's email contains `e2e`, and nothing that must SURVIVE runs is ever
  named that way. Each spec deletes its own state, so the rule is currently satisfied by
  self-cleanup; port Lettuce's `sweep-residue` global-setup pass if aborted runs start leaving
  residue that self-cleanup misses.
- Artifacts must be unique-named and list asserts filter- or sort-anchored — never bare page-1
  assumptions. A future spec minting globally-visible state (banners, org-wide notifications)
  runs in its own dependent project phase, not in the parallel pool.

## What's covered

**Each spec's full design lives in its scenario file under [`scenarios/`](scenarios/README.md)** —
versioned natural-language test-design artifacts (actors, owned state, numbered steps, expected
outcomes). **A new or behaviorally changed test lands with its scenario file and its line below in
the same commit** — this list is the coverage map, the scenario file is the design.

- [`accessibility.spec.ts`](scenarios/accessibility.md) — axe WCAG A/AA smoke: login + the
  authenticated list/form pages (`/`, `/contracts`, `/contracts/new`, `/contracts/import`, `/contracts/infer`, `/domains`, `/systems`,
  `/environments`, `/teams`, `/users`, `/users/new`, `/feature-flags`, `/change-password`, `/changelog`, `/errors`),
  the detail pages of an API-seeded fixture contract (contract, version in Source and Reader, edit,
  new version, compare, team, edit-user, user-features), `/reset-password`, the not-found page, and
  the overlays scoped to their dialog (the notifications drawer, the Try it drawer, a registry editor
  modal); `color-contrast` included (the theme's tokens are AA-tested in `web/src/theme.test.ts`).
- [`auth.spec.ts`](scenarios/auth.md) — login / logout / invalid credentials / guarded deep link with query and hash;
  explicit sign-out from a non-home protected page returns the next sign-in to the Hierarchy,
  including while server revocation is delayed.
- [`sso.spec.ts`](scenarios/sso.md) — approved Okta linking, deep-link restoration, provider logout,
  password fallback and refusal of unknown users with automatic provisioning disabled.
- [`session-cache.spec.ts`](scenarios/session-cache.md) — automatic sign-out followed by a different
  account keeps the previous account's cached notification count hidden while the new read waits;
  a cross-tab switch also discards a delayed inference result and its open form state.
- [`changelog.spec.ts`](scenarios/changelog.md) — the what's-new dot on a fresh device
  leads to the changelog via the version stamp and clears once read (no language switching
  — it runs as the seed admin; see `i18n.spec.ts`).
- [`tutorials.spec.ts`](scenarios/tutorials.md) — the grouped tutorial library at phone width,
  replayable four-step app overview, contextual Hierarchy guide and visual aid, header placement,
  focus restoration, and non-menu fallback. The journey is read-only.
- [`contracts.spec.ts`](scenarios/contracts.md) — the core loop, as three serial tests on one
  contract: (1) import an OpenAPI document as a contract's first version (name/version prefilled
  from the document) → a minor version with a broken `$ref` stored through Save-anyway → the two
  compared; (2) 1.0.0 proposed and activated (text locked) → the Reader opened (the operation card,
  an axe scan, remembered across a reload) → downloaded → a breaking change against it flagged by
  the live check until the Major bump → the History section read; (3) teardown through the delete
  rules (draft deletes, an active version blocks the contract, deprecate → retire, then delete),
  waiting for the destination contract page before using its shared action menu;
  plus a regular user's read-only tree, page and list.
- [`toadie-adoption.spec.ts`](scenarios/toadie-adoption.md) — explicit API adoption setup, parallel and unmatched declarations, ODCS reader/report exports, and failed-refresh retention.
- [`toadie-datasets.spec.ts`](scenarios/toadie-datasets.md) — API and ODCS mappings to one Toadie instance, explicit multi-dataset links, deduplicated roles, unknown adoption and no database-dependency inference.
- [`toadie-usage.spec.ts`](scenarios/toadie-usage.md) — configure an encrypted connection, link multiple APIs, display declared provider/consumer usage, restart a scan when the upstream revision changes, and preserve the last coherent observation when revisions keep changing or GraphQL fails.
- [`toadie-registry-sync.spec.ts`](scenarios/toadie-registry-sync.md) — preview/import/link Port registries, preserve local IDs and team authorization, refresh metadata, retain missing-source records, and detach for local editing.
- [`release-lines.spec.ts`](scenarios/release-lines.md) — older-minor maintenance backports while
  a newer major stays active, deprecated-version baselines, independent support policies and
  pinned recommendations, line filtering, accessibility, and ending support without retiring versions.
- [`lifecycle-plans.spec.ts`](scenarios/lifecycle-plans.md) — lifecycle dates, migration instructions
  and a replacement release line persist without automatic transitions; retirement reviews an owned
  Toadie fixture's declared consumer/system/team and requires explicit acknowledgement; a Markdown
  report download includes saved plans and all declared roles independently of table filters,
  keeping runtime-unknown usage separate from explicit adoption declarations.
- [`lifecycle-overview.spec.ts`](scenarios/lifecycle-overview.md) — the catalog-wide release-line view:
  name and deadline/attention filtering, summary-count drill-down, migration-plan completion through
  the shared policy modal, no-date discovery, contract-level impact limits and runtime-unknown
  caveats, accessibility and screenshot.
- [`review-inbox.spec.ts`](scenarios/review-inbox.md) — personal and catalog scope, follower
  attention, document review navigation, comment/decision semantics, superseded rounds,
  withdrawn/reproposed content and publication; accessibility and mobile verification.
- [`version-reviews.spec.ts`](scenarios/version-reviews.md) — owner review requests, collaborator
  discussion/approval, outdated decisions after editing, fresh review rounds, optional publication
  with changes requested, mobile layout, accessible read-only history and both pagination levels.
- [`errors.spec.ts`](scenarios/errors.md) — the catalog-wide Errors report: a soft-error version
  stored via the `allowInvalid` waiver shows up with its `OAS_PARSE` finding badge, the "Error"
  severity chip narrows it away and back, and its version link opens the version page; teardown of
  the contract and its registries.
- [`list-mutation-refresh.spec.ts`](scenarios/list-mutation-refresh.md) — held first filter/search/sort responses cannot restore deleted Users, Teams, Domains, Systems, Contracts or Toadie connections; a held Feature Flags response cannot undo a successful toggle.
- [`environments.spec.ts`](scenarios/environments.md) — the try-it targets registry: an admin
  creates an environment on a throwaway system with HTTP + PostgreSQL targets (the stack's own
  services), edits it leaving the password blank (the stored secret is kept — the badge stays),
  deletes it; a regular user's read-only list; a held initial filter response cannot restore a deleted row.
- [`tryit.spec.ts`](scenarios/tryit.md) — live conformance: an environment pointing at the stack's
  own Postgres, an imported ODCS contract declaring the `users` table with one bogus column, Try it →
  Run → the sample table and the `COLUMN_MISSING`/`COLUMN_EXTRA` findings; teardown of everything.
- [`infer.spec.ts`](scenarios/infer.md) — contract inference: a pasted HTTP exchange becomes an
  OpenAPI draft (the templated path and the `INFER_PATH_TEMPLATED` note reviewed before saving),
  and a PostgreSQL table described live through an environment becomes an ODCS draft (`physicalType`,
  a property and its primary key checked in the preview) — both opened in the ordinary editor and
  saved as DRAFT through the ordinary Import flow; an existing contract preserves a chosen
  version through inference → new-version editor → save, waiting for the version-creation
  response before asserting navigation; teardown of everything.
- [`i18n.spec.ts`](scenarios/i18n.md) — the synced per-user language: a throwaway user
  switches to Polish, the choice survives a reload AND a wiped-device re-login (served from
  the stored value), and the admin's English flips it back; seeded accounts stay English.
- [`notifications.spec.ts`](scenarios/notifications.md) — following a contract: a throwaway user
  follows it, the admin saves a version, the follower's bell announces it (the actor hears
  nothing), Open lands on the version and marks it seen, unseen + Mark all as seen drive the
  badge; teardown of the contract, registries and user.
- [`mfa.spec.ts`](scenarios/mfa.md) — email MFA + the flags surfaces: the /feature-flags
  row switch and per-user editor round-trip a throwaway user's MFA flag; an MFA-enabled
  account signs in using the fully revealed generated password and the emailed 6-digit code
  via Mailpit (skips itself without it).
- [`password-reset.spec.ts`](scenarios/password-reset.md) — the forgot-password flow:
  neutral confirmation + per-email throttle for unknown addresses; the full email roundtrip
  through the compose stack's Mailpit. The original refresh token stops working when the new
  password is stored. The test then checks both passwords. The roundtrip skips without Mailpit.
- [`registries.spec.ts`](scenarios/registries.md) — the Domain → System registries: two domains,
  a system inside one, the holds-systems 409 on delete, the move by editing the domain, cleanup;
  a regular user's read-only pages.
- [`teams.spec.ts`](scenarios/teams.md) — the flat-teams registry: create through the modal →
  add a member from the searchable picker → rename → remove the member → delete from the list;
  a regular user's read-only list and roster (no New team, no row menu, no picker).
- [`users.spec.ts`](scenarios/users.md) — the account lifecycle: create via the one-time
  password reveal → the new user's limited view + self password change → promotion →
  deletion → the dead login; own-row protections on the admin's row.

Specs log in with the seeded admin (`admin@covenant.local`, password `changeme`), and use unique
content where they create any — so they don't depend on a clean database or absolute counts.

### Logging in

`createUserViaUi()` waits for the one-time password reveal to render before reading the
password. A click on Show password alone is not evidence that the mask has been replaced.
Every journey that creates a user through this shared helper inherits that synchronization.

`helpers.login()` drives the **real login form** (clearing any leftover `covenant.auth.*`
localStorage session first — while one exists, `RedirectIfAuthed` bounces `/login` away and the
form never renders). Development stacks lift the per-IP login bucket
(`security.rateLimit.loginPerMinute`, 1000/min in development vs 10/min in production), so
form-driven logins aren't throttled. When the suite grows enough that per-spec form logins
dominate runtime, port Lettuce's API-minted-session fast path (write the `covenant.auth.*` keys the
SPA itself persists, falling back to the real form) — keep specs whose subject *is* a credential
on the real form driver.

## Deliberately not covered

- **Login lockout (429)** — five failed logins would lock the seed admin for 15 minutes in the
  shared database and poison the rest of the run. Covered by `LoginThrottleTest` /
  `LoginLockoutTest` (server).
- **Token refresh / expiry (clock-driven)** — real expiry needs clock control; covered by server
  tests (`RefreshTest`) and the `web/src/api/api.test.ts` unit tests. (Lettuce additionally
  covers the browser-side refresh behavior via `page.route` fault injection — port
  `error-handling.spec.ts` when the SPA grows surfaces worth failing.)
- **The authz matrix** — covered by the server tests (`GuardsTest`, `AnonymousAccessTest`); E2E
  asserts only user-visible consequences.
- **Dark-mode rendering** — the palette is theme-owned (`web/src/theme.ts`); no e2e asserts
  colors, and there is no visual-regression suite.
- **Responsive / cross-browser / visual automation** — the suite deliberately runs a single
  **Desktop Chrome (chromium) project** only, with no mobile project or screenshot comparison;
  layout relies on Mantine semantics plus the role/label-based locators every spec uses.
  Accessibility gets the `accessibility.spec.ts` axe smoke.

Reports/artifacts land in `playwright-report/` and `test-results/` (git-ignored).

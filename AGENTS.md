# Repository Guidelines

## Sources of Truth

This file is the Codex entry point. Before changing or reviewing code, also read the relevant
sections of `CLAUDE.md`; when working under `web/`, read `web/CLAUDE.md` as well; when working under
`checker/`, read `.claude/docs/checker.md`. `CLAUDE.md` uses Claude's `@...` import syntax to
reference the cross-cutting conventions in `.claude/docs/` (persistence, list endpoints,
security, authorization, observability, testing, contract standards, the checker); Codex must
open the applicable files directly. Together those files contain the detailed, actively
maintained domain, security, persistence, UI, and testing conventions shared by the project. For
API work, `api-guidelines/API-GUIDELINES.md` is authoritative and its stable rule IDs should be
cited in reviews. If documentation and executable configuration disagree, the configuration and
code win; update the affected guidance in the same change. Keep this entry point's feature,
package, and command summaries synchronized when those surfaces change; detailed conventions
remain in the shared references rather than being copied here.

Covenant deliberately mirrors [Toadie](https://github.com/liveweird/toadie) and
[Lettuce](https://github.com/liveweird/lettuce). The implemented surface includes
authentication/session handling (JWT pair, revocation blocklist, optional Okta/OIDC sign-in
with administrator-approved account linking and persisted SSO sessions, capacity-bounded lockout,
rate limits), capacity-bounded email MFA and password reset, admin-managed users and per-user
feature flags, the synced user language,
shared paging, and the React shell (nav model, command palette, guided tutorials, theme, changelog). The catalog
and its SPA are implemented: flat teams with rosters; the Domain → System → Contract → Version
hierarchy; team/user ownership; SemVer and lifecycle rules; parallel major release lines with
independent support policies, deprecation/migration plans, deadline reminders and stable recommendations; read-only provider/consumer usage and optional declared adoption from
Toadie's Port ontology; optional one-way domain/system/team metadata synchronization from
Toadie with explicit admin linking and local memberships; validation, lint, and breaking-change
detection including Apache Avro reader/writer compatibility for AsyncAPI payloads; import with
dry run, guarded URL fetch, source references and sync, diff, download,
and export; history, followers and in-app notifications; optional version reviews with a
personal/catalog review inbox; lifecycle overview; shareable migration and impact reports; and catalog facets. ADMIN-curated
Environments hold HTTP, Kafka, and PostgreSQL targets with passwords encrypted at rest. Try-it
executes requests against those targets and reports live conformance findings. The contract
reader renders a server-produced model alongside the source/editor views. The Errors report
aggregates stored findings; compatibility compares two versions in both directions. Inference
builds unsaved drafts from HTTP exchanges, message payloads or database descriptions, with Observe
capturing samples through Environments. The checker sidecar
and quality gates cover the implemented stack. When adding a capability one of the two siblings
already has, **port its implementation rather than inventing a new one**; `CLAUDE.md` lists
where each one lives.

`.claude/docs/contract-standards.md` is the local domain reference for the formats Covenant
stores and validates (OpenAPI, AsyncAPI, ODCS, JSON Schema, Avro, SemVer). Consult it before
designing contract behavior; re-check its linked upstream sources when introducing a new
validation rule. The official JSON Schemas are vendored under
`server/src/main/resources/schemas/` and are never hand-edited.

The playbooks in `.claude/skills/` are useful repository-local references even outside Claude:
`api-review` covers the two-pass OpenAPI review, `run-stack` covers packaging/deployment, and
`verify` covers browser verification and cleanup.

Reusable manual-test documents live in `samples/contracts/` (OpenAPI, AsyncAPI, and ODCS;
clean, warning-only, and intentionally invalid examples). Its README describes the expected
findings and the Python API loader. Keep sample expectations synchronized with validator changes;
load them with `python3 samples/contracts/load.py` or validate without catalog writes using
`--check-only`. Preserve sample records explicitly requested by the user as persistent demo data.
The independent `samples/contracts/evolution/` files exercise a published AsyncAPI Avro baseline
against compatible and incompatible candidates; they are not part of the DRAFT-only loader.

## Project Structure & Architecture

This is a Kotlin/Gradle backend plus three standalone npm workspaces:

- `core/` is Kotlin Multiplatform (currently JVM-targeted) and owns the shared OpenTelemetry SDK
  bootstrap.
- `server/` is the Kotlin/JVM Ktor application. Feature packages live directly under
  `server/src/main/kotlin/`: `auth`, `users`, `teams` (the flat-teams registry with rosters —
  the small-registry template), `domains` and `systems` (the Domain → System registries),
  `environments` (per-system connection targets), `notifications` (recipient-scoped inbox), and
  `contracts` (the contract catalog — contracts, SemVer/lifecycle versions, the checks pipeline
  under `contracts/checks` (including `AvroBreaking`), import/export/sync, events/followers,
  facets, and the tree).
  `contracts/tryit` owns live HTTP/Kafka/SQL conformance, `contracts/render` owns the reader's
  normalized view models, and `contracts/infer` derives draft documents from samples. Copy `contracts/` for a full feature with ownership and sub-collections;
  see `CLAUDE.md` "Package layout" for the detailed map. Cross-cutting wiring and policy live
  in `plugins/`, `audit/`, and `authz/`; database, mail, encryption at rest (`infra/crypto`),
  paging, and shared validation infrastructure live in `infra/`; `infra/config` validates numeric startup settings and `infra/Failures.kt` preserves cancellation.
- `toadie/` under the server feature packages owns ADMIN-curated encrypted connections,
  contract-to-Port API/dataset links, bounded GraphQL reads and refresh, and cached provider/consumer
  projections. Toadie 2.12+ revisions guard every scan with one bounded restart; scheduled
  refreshes can reconfirm an unchanged graph, while manual refreshes always scan fully.
  Read `.claude/docs/toadie-integration.md` before changing this boundary.
  Optional API major-line and dataset version declarations use a separate paged reader and
  report projection; `.claude/docs/toadie-adoption.md` defines unknowns, environment scope
  and discrepancy handling. Declarations never alter architecture counts or prove runtime use.
  Registry metadata sync is documented in `.claude/docs/toadie-registry-sync.md`; imported
  teams never grant permissions, and upstream disappearance never deletes local dependents.
- `server/src/main/resources/application.yaml` declaratively registers application modules.
  `main.kt` only starts `EngineMain`; do not wire features from it. Module order matters because
  modules publish and consume Ktor application attributes.
- PostgreSQL is the only database. Flyway migrations under
  `server/src/main/resources/db/migration/` are the schema source of truth; Exposed over a bounded R2DBC pool is
  used for runtime queries (see `.claude/docs/persistence.md` for sizing and acquire budgets). Never introduce runtime DDL such as `SchemaUtils.create`, and never
  edit an applied migration, including its comments: Flyway checksums are pinned by
  `MigrationChecksumTest`; add a new migration instead.
- `server/src/main/resources/openapi/documentation.yaml` is the hand-maintained API contract.
- `web/` is a standalone Vite + React 19 + TypeScript SPA. Gradle does not build it. Source is
  organized into `pages/`, `components/`, `hooks/`, `utils/`, `api/`, `changelog/`, and bilingual
  resources under `locales/{en,pl}/`.
- `checker/` is a standalone Node 26 + TypeScript service: Spectral, `@asyncapi/parser`, and
  `@asyncapi/diff` behind `POST /check`, reached by the server only, on an internal network
  with no route out. Its HTTP contract is `checker/openapi.yaml`.
- Backend tests are in `server/src/test/kotlin/`, colocated frontend tests use `*.test.ts(x)`,
  checker tests are in `checker/test/`, and Playwright journeys are in `e2e/tests/*.spec.ts` with
  their design artifacts in `e2e/scenarios/*.md`.

Routing is feature-local. Cross-cutting Ktor wiring functions are named `configureXxx` and must be
registered in `application.yaml`. `plugins/Routing.kt` is only the final SPA/static-file catch-all.

## Build, Test, and Development Commands

- `docker compose up --build`: build and run PostgreSQL, the checker, the API, and the SPA at
  `http://localhost:8082` (sign in as `admin@covenant.local` / `changeme`); Mailpit captures
  reset and MFA email at `http://localhost:8027`.
- `docker compose up postgres mailpit`: start the development database on **5434** and mail catcher.
  For a host-run JVM, run `cd checker && npm run dev` separately and set
  `CHECKER_URL=http://localhost:9090`; the Compose checker has no host port.
- `./gradlew build`: compile and verify the Gradle modules with the JDK 21 toolchain (the local
  dev JDK is pinned in `mise.toml`).
- `CHECKER_URL=http://localhost:9090 ./gradlew :server:run`: start Ktor/Netty on port 8082 with the source checker.
- `./gradlew test` or `./gradlew :server:test`: run Kotlin tests; Docker is required for
  Testcontainers (OrbStack without `/var/run/docker.sock`: export
  `DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock`).
- `./gradlew :server:test --tests "<fully-qualified test name>"`: run one backend test.
- `./gradlew detekt`: static analysis over `core` + `server` — zero-findings gate, no baseline.
  Tune rules in `config/detekt/detekt.yml` with a documented rationale; never add an
  uncommented `@Suppress`.
- `./gradlew :server:checkDependencyAlignment`: one version per aligned dependency family.
- `./gradlew :verifySettingsPluginAudit :buildEnvironment :core:buildEnvironment :server:buildEnvironment :dependencies :core:dependencies :server:dependencies --write-locks`:
  refresh the resolved project and plugin inventory for vulnerability scanning; review the locks.
- `cd web && npm run dev`: start Vite on port 5175, proxying `/api` to Ktor on :8082.
- `cd web && npm run build && npm run lint && npm test`: type-check, bundle, lint, and run Vitest.
- `cd web && npm run test:coverage`: run frontend coverage gates. `npm run knip`: dead-code gate.
- `cd web && npm run lint:api && npm run check:api && npm run test:api`: lint both API guideline profiles, verify type parity without writes, and test the lint gate.
- `cd web && npm run gen:api`: regenerate `web/src/api/schema.ts` from the OpenAPI contract.
- `cd checker && npm ci && npm run lint && npm run knip && npm run typecheck && npm run test:coverage && npm run build`:
  the checker's gates; `npm run dev` runs it on :9090.
- `cd e2e && npm ci && npx playwright install chromium && npm test`: install and run Playwright
  against the full stack on port 8082. `npm run lint`, `npm run knip`, `npm run typecheck`, and
  `npm run check:scenarios`, and `npm run test:setup` are the Docker-free gates.
  Setup reuses or starts the default stack and leaves services and volumes intact.
- `.github/workflows/ci.yml` runs the server, strict Gradle dependency integrity and lockfile vulnerability scan, web, checker, sample-loader, and e2e-static gates on pushes to
  `master` and on pull requests
  (including server OpenAPI coverage and frontend spec → `schema.ts` drift, and builds both
  images on `master`); `e2e.yml` runs the blackbox suite nightly against `master` and on demand.

For a clean frontend install, use `cd web && npm install --legacy-peer-deps`;
`openapi-typescript` declares a TypeScript 5 peer while the project uses TypeScript 6. Keep the
Gradle and npm toolchains disjoint.

For dependency updates, read `.claude/docs/dependencies.md`: it covers automated update scopes,
compatibility pairs, image/JDK verification, and the maintenance checks for pins outside Dependabot.

Package deployments with `./gradlew :server:installDist`. Never use `buildFatJar`: merging Flyway
service descriptors breaks plugin discovery at runtime — `server/build.gradle.kts` disables the
Shadow tasks, so `build` no longer produces a fat JAR and the entry points fail with that reason. JVM runtime flags are intentionally set in
`server/build.gradle.kts`; consult `.claude/skills/run-stack/SKILL.md` before changing them.

## API and Backend Conventions

Follow `api-guidelines/API-GUIDELINES.md` for resource naming, pagination, filtering, sorting,
errors, statuses, auth, and conformance. All error bodies are RFC 7807
`application/problem+json`. Keep authorization checks before resource-dependent validation so
callers cannot infer inaccessible state (403 wins over 400). List endpoints use the
`{items, page, pageSize, total}` envelope and the already-ported `infra/paging` machinery; copy
the users list implementation (and Toadie's catalog list, `toadie/server/src/main/kotlin/catalog/`)
rather than parsing pagination, filters, or sorting again (see `.claude/docs/list-endpoints.md`).

When an API changes, update all of the following in the same change:

1. Route/service behavior and focused tests.
2. `server/src/main/resources/openapi/documentation.yaml`.
3. The generated `web/src/api/schema.ts` via `npm run gen:api`.
4. API guideline conformance, using the Spectral ruleset and review checklist described in
   `.claude/skills/api-review/SKILL.md`.

The server's OpenAPI document declares 3.1.0 but uses only 3.0-compatible constructs for the
conformance harness; `OpenApiSpecTest` guards this restriction. It applies to Covenant's own
API contract, not the contract documents stored in the catalog.

Use `V<number>__description.sql` for migrations. Business entities follow the established
soft-delete convention (`marked_as_deleted`, active-row filtering on every read/count/mutation,
and partial unique indexes where deleted values may be reused); follow the detailed pattern in
`.claude/docs/persistence.md` rather than inventing a variant. Emit structured `audit(...)`
events for security-relevant mutations and denials, and never log passwords or tokens. Contract
product history and followers' in-app notifications are separate from the security audit trail.
History-bearing contract mutations use `ContractActivity.record` after the mutation commits:
it creates follower notifications (excluding the actor), then appends the history event.
Extend these trails through that shared entry point; see `.claude/docs/observability.md` and
`.claude/docs/persistence.md` for event conventions and the separate-transaction failure model.

Contract content is readable by every authenticated user; writes are scoped to the owning team's
members, the owning user, or ADMIN; ownership transfer is ADMIN-only. Versions must be unique
per contract by SemVer precedence (build metadata does not create a distinct version). Versions may
be added out of order for backports. Major-derived release lines carry independent support policies
and recommendations; see `.claude/docs/release-lines.md`. The catalog-wide Lifecycle overview (`/lifecycle`, API
`/api/v1/contracts/lifecycle-overview` and `/summary`) reads nonempty major lines, UTC deadline
attention and cached contract-level usage; it never transitions lifecycle or refreshes Toadie.
Its filters and summary share SQL predicates, with batched usage counts. Content is editable only
in DRAFT/PROPOSED, and only DRAFT versions can be deleted; published versions follow the
lifecycle transition matrix in `contracts/Lifecycle.kt`.

Optional version reviews live on the version page: writers request a round on PROPOSED content;
other authenticated collaborators approve/request changes, and all can discuss the open round.
The requester cannot decide on their own request. Content revisions prevent outdated approvals
from reviving; content edits and lifecycle changes close rounds atomically. Reviews never block
publication. Read `.claude/docs/version-reviews.md` before changing this behavior.

The Review inbox (`/reviews`, API `/api/v1/version-reviews/inbox` and `/summary`) shows the
latest round for each active PROPOSED version. Personal scopes use actual ownership/team
membership and follows, never ADMIN's write override. Attention counts identify awaiting
decisions, requested changes and closed rounds needing replacement; no assignment or approval
gate is implied. See `.claude/docs/review-inbox.md` for filtering and caller-cache semantics.

Validation has two classes. Unparseable documents and type mismatches are hard `400`s that
cannot be waived. Schema, semantic, and lint findings are
soft: an `ERROR` blocks a strict save, `WARN`/`INFO` never block, and create/replace may
explicitly use `allowInvalid=true`. The editor exposes that waiver as Save anyway; import always
waives soft findings, while the `/check` endpoints perform the same classification without
storing anything. Unsupported AsyncAPI/ODCS versions remain soft SCHEMA errors in API v1 for
compatibility; they cannot be validated completely but can be explicitly waived. Findings merge
the JVM's verdicts with the checker sidecar's schema, semantic, lint, and breaking-change
verdicts; an unreachable checker degrades to a report-only
`CHECKER_UNAVAILABLE` finding. The document text is stored byte-exact and never rewritten.

Breaking changes use the highest ACTIVE or DEPRECATED predecessor strictly below the candidate
in its major line; absent one, they use the highest eligible lower-major version. RETIRED versions
are excluded. A recommendation is separate from this comparison baseline and from deployment state.
Writes revalidate current ownership and the prepared check context under the parent contract
lock; stale baselines, recheck content or sync references return `409`. Each import item commits
its contract/version pair atomically after one check pass. See `.claude/docs/persistence.md`.
A break without a major version bump adds the soft, waivable `BREAKING_WITHOUT_MAJOR_BUMP`
error. Try-it findings use `CONFORMANCE`: they describe a live observation and are never stored
on the version. HTTP requests, Kafka publish/tail, and read-only SQL sampling run on the server
against an ADMIN-curated Environment; Kafka publishing additionally requires contract write
access. Consult `.claude/docs/security.md` for the distinct URL-fetch and Environment trust
boundaries, and `.claude/docs/contract-standards.md` for conformance and reader-model rules.

Use four-space indentation, preserve existing package boundaries, PascalCase for Kotlin types,
and camelCase for functions and variables. Name backend test classes `*Test`.

## Frontend Conventions

Use two-space indentation, PascalCase for React components, and the existing shared
components/hooks instead of cloning transport, error-mapping, or session logic.
The design system is owned by `web/src/theme.ts`, `web/src/themeVariables.ts` (AA-tested colour
tokens, guarded by `theme.test.ts`), and `web/src/theme.module.css`: the brand purple
(`covenant` tuple) is reserved for primary actions, active navigation, and focus; don't
reintroduce stock-blue actions or stock-green success states (success is teal, a blocking error
is red, a waived finding is orange). Keep accessibility roles, labels, and semantic tables stable
because tests and Playwright use them as contracts.

After successful mutations while a list remains mounted, use `utils/queryRefresh.ts` to cancel
pending reads before invalidating all affected query prefixes. This prevents an initial filtered
fetch from restoring pre-mutation rows while `keepPreviousData` displays the previous page;
see `web/CLAUDE.md` for the shared refresh convention.

All user-facing strings must use react-i18next. Keep English and Polish resources in parity
(enforced by `locales/parity.test.ts`); Polish uses inclusive slash forms. Errors render inline
as red Alerts; follow `web/CLAUDE.md` for the exact transport, i18n, and theming patterns.

Pages are lazy and use shared `PageHeader` chrome; navigation is defined once in
`utils/navigation.ts` for the sidebar, user menu, and command palette. User creation/reset
passwords are generated client-side and revealed exactly once; the server never returns plaintext
passwords. The selected UI language is also stored on the user and drives server-composed email.

`web/src/changelog/version.ts` (`APP_VERSION`) is the sole source of the displayed app version;
the Gradle snapshot version is unrelated. A release adds the newest bilingual markdown entry to
`web/src/changelog/entries.ts` and bumps `APP_VERSION` in the same change; tests pin their parity.
Publication also requires an annotated version tag at the verified master release commit and
matching bilingual GitHub release notes; follow `.claude/docs/app-releases.md`. Test-only or
documentation changes can retain the app version and never move an existing release tag.

## Testing and Verification

Use Kotlin Test/Ktor Test Host, Vitest with Testing Library (web and checker), and Playwright for
cross-stack journeys. Add focused regression coverage for behavioral changes. Backend tests boot
PostgreSQL through Testcontainers, apply every Flyway migration, and include the V3 seed admin; use
unique markers (`uniqueEmail(...)`) instead of asserting global counts.

Every `/api/` interaction made through the shared backend test clients is checked against OpenAPI.
Prefer `jsonClient()`/`authedClient()` so tests do not bypass conformance validation. `check`
enforces the Kover floors in `server/build.gradle.kts` and the Vitest floors in
`web/vite.config.ts` / `checker/vitest.config.ts`. Re-measure and raise floors as coverage
improves; do not lower them to accommodate new code. Any test-local Mantine provider must set
`env="test"` so popovers and selects work under happy-dom.

A new or behaviorally changed e2e test lands with its scenario file in `e2e/scenarios/` and its
coverage-map line in `e2e/README.md` in the same commit (`npm run check:scenarios` enforces the
parity); scenario headings and Playwright test titles must match exactly. For nontrivial cross-stack
behavior, verify through the SPA using the workflow in `.claude/skills/verify/SKILL.md`, and clean
up any records created in the development database.

## Commit, Documentation, and Security

Use Conventional Commit subjects such as `feat:`, `fix:`, `fix(e2e):`, and `docs:`. PRs should
explain behavior and risk, list verification commands, link issues, and include screenshots for UI
changes. Keep migrations, API contract, generated schema, tests, and both translations
synchronized when applicable.

Never commit production JWT, database, or checker secrets. Committed `changeme` values and
development keys are burned demo credentials; production mode deliberately refuses them (the JWT
fail-closed check in `plugins/Security.kt` and the seed-password check in `infra/db/Bootstrap.kt`).
Mail transport is also fail-closed: production refuses the `log` transport, and SMTP with a blank
host fails in every mode. The compose demo uses SMTP through Mailpit; the image defaults to
disabled mail, where reset and MFA-dependent flows return 503. Environment passwords use the
shared `infra/crypto/FieldCipher` encryption-at-rest machinery and are write-only in API DTOs
(`hasPassword` is exposed instead); production refuses burned encryption keys. The checker is
reachable only from the app (compose internal network / k8s NetworkPolicy) and never fetches
anything itself.

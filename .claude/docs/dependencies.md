# Dependency maintenance

Dependency declarations and lockfiles are the source of truth. Keep Gradle and the three npm
workspaces independent; do not upgrade to the newest major merely because it is available.

Outstanding coordinated major-version migrations are tracked in the
[product backlog](../../BACKLOG.md). Recheck current upstream compatibility and advisory data
before acting on a dated triage decision.

## Update automation

`.github/dependabot.yml` checks Gradle, each npm workspace, GitHub Actions, Dockerfiles,
Kubernetes image references, and Compose weekly. Ordinary minor/patch updates are grouped by
workspace. Vitest and its coverage plugins form a separate group so their exact-version peers
move together. The Gradle bulk group excludes Exposed and the Netty/Reactor/OpenTelemetry
families: their pins need individual compatibility review before integration. Exclusion from a
group does not ignore an update or exempt it from review. TypeScript major updates are explicitly
ignored in all three npm workspaces until the coordinated migration is ready.

Dependabot vulnerability alerts and security update PRs are enabled in the GitHub repository
settings. These are separate from the version-update configuration. Security updates still need
the normal checks; never auto-merge a breaking migration to clear an alert.

Dependabot does not cover every declaration here. At each monthly maintenance pass, inspect the
exact JDK pin in `mise.toml`, Ktor's imported catalog in `settings.gradle.kts`, image literals in
`server/src/test/kotlin/{PostgresTestSupport,KafkaTestSupport}.kt`, and the runtime versions actually
used by cached images and local tools. Compare official release metadata, not just open PRs.

## Compatibility boundaries

- Keep TypeScript on the supported shared major across web, checker and E2E. TypeScript 7 needs
  a coordinated migration: the current ESLint tooling requires TypeScript below 6.1, and
  `openapi-typescript` uses the compiler API and declares TypeScript 5. The existing web
  `--legacy-peer-deps` exception permits TypeScript 6; it is not permission to bypass arbitrary
  peer conflicts. In particular, all Mantine packages must use the same release.
- Match `@types/node` to the Node runtime major. Keep production on an LTS line. Pin CI to the
  same patch as mise and the Docker images so the runner cannot reuse an older cached
  patch. [Node 26.15.1 release notes](https://nodejs.org/en/blog/release/v26.15.1/).
- Upgrade React/React DOM and their type packages together. Upgrade Vitest and
  `@vitest/coverage-v8` together and validate coverage without lowering floors.
- Preserve the Jackson 2/networknt 2 boundary until the full validator stack can migrate:
  networknt 3 accepts Jackson 3 `tools.jackson` nodes, which are incompatible with the Jackson 2
  nodes shared by the current parser and schema/Avro pipeline.
- Read the current rationale in `gradle/libs.versions.toml` before moving Exposed,
  Netty/Reactor Netty, or OpenTelemetry. Inspect published BOMs/POMs as well as release notes.
  `:server:checkDependencyAlignment` must pass, but alignment alone does not prove compatibility.
  Reactor core/pool/Netty carry different versions: the gate checks each against the Reactor BOM
  constraints, rather than demanding identical version numbers. The gate also fails when the
  resolved `io.netty` version differs from the one reactor-netty declares in its own pom, so
  lifting `netty` ahead of the reactor-netty line is caught rather than merely discouraged — a
  single Netty version across the classpath is necessary but not sufficient. The December 2026
  [Netty security release](https://netty.io/news/2026/12/07/4-2-22-Final.html) has a specific
  allowance for Reactor Netty 1.3.9 declaring 4.2.20.Final with all Netty modules resolved to
  4.2.22.Final. Remove the allowance when the pinned Reactor train declares the fixed version.
- The checker's AsyncAPI and Spectral packages share a mixed Stoplight type graph. Review their
  peer/transitive requirements and real fixture verdicts before changing the direct type major.

## Runtime and image verification

Keep PostgreSQL on the same tested major/minor across Compose, Kubernetes and Testcontainers.
External images use exact release tags and reviewed multi-platform digests where available;
refresh both together. The tag describes the intended version, while the digest selects bytes.
A local rebuild without an updated base digest does not pick up security fixes. Verify
`java -version`, `node --version`, and `postgres --version` inside the selected images when
changing runtime pins. A `mise` version identifier may differ from the Java version it installs;
record the actual binary version when verifying a JDK patch.

Use the build-specific local Kubernetes image workflow in
`.claude/skills/run-stack/SKILL.md`. Do not redeploy a mutable `latest` tag and assume every node
has the same image. Never remove development database volumes as part of an update.

## Acceptance checks

Refresh each changed workspace from its committed lockfile. For Gradle changes, regenerate the
project and buildscript locks with the command below and review their diff. Run each changed
workspace's documented lint, dead-code, type, test/coverage and build gates; regenerate frontend
API types and confirm there is no unexplained schema drift. Run `npm audit` in all three
workspaces and distinguish runtime
advisories from development-only exposure. For Gradle changes, run the complete build and
alignment gate on the pinned JDK; database changes need a fresh Testcontainers database and the
complete server suite, including concurrency cases. An Exposed stall investigation needs
`:server:test --rerun-tasks`, not a passing isolated CRUD test.

Build the application and checker images, verify health and representative sample contracts,
and run the full Playwright journeys after cross-stack updates. Preserve the user's sample
records and clean up only verification-owned data. Existing Dependabot PR checks are evidence
for their recorded commit only; refresh against current master before merging. A version check
or npm audit is not a comprehensive JVM/container vulnerability scan.

## Node 26 LTS migration (2026-12-11)

The three npm workspaces, CI jobs, local mise toolchain, SPA/checker build images and the E2E SSO
stub use Node 26.15.1 (updated 2026-12-26). Node 26 (Lithium) is an Active LTS line. 26.15.1 is a
maintenance patch on top of the 26.15.0 security release. The Alpine image is pinned to the reviewed
multi-platform manifest digest
`sha256:5f34ae846dc28d3666d2929d94301a3cf79ca946c36f467525ee869dfb171e33`.
All three workspaces use `@types/node` 26.6.12, matching the runtime major.
[Node release status](https://nodejs.org/en/about/previous-releases),
[Node 26.15.0 security release](https://nodejs.org/en/blog/release/v26.15.0),
[Node 26.15.1 release](https://nodejs.org/en/blog/release/v26.15.1), and
[official Node image tags](https://hub.docker.com/_/node/tags?name=26.15.1-alpine).

## PostgreSQL 18.7 maintenance (2026-12-11)

Compose, Kubernetes and Testcontainers use the exact
`postgres:18.7-alpine3.24@sha256:ac1095d3d8f13389d89c7e136adc59e9052b550bb5be1cd5f32348e81502a35a`
multi-platform image. The [PostgreSQL 18.7 release notes](https://www.postgresql.org/docs/18/release-18-7.html)
permit an in-place update from 18.6 without dump/restore. They call for targeted reindexing only for bare `bpchar` B-tree indexes, potentially
affected GIN indexes, `gist_trgm_ops` indexes, and TOAST indexes affected by an earlier concurrent
reindex. Covenant's migrations use none of those index definitions (`CHAR(n)` is explicitly not
the affected bare `bpchar` type), so this update adds no database migration or blanket reindex.
Deployments that use PostgreSQL incremental backups must take a new full backup after updating;
the supplied local Compose and Kubernetes configurations do not configure incremental backups.

## Vulnerability scan record (2026-09-24)

With Node 24.21.0 and npm 11.19.0, `npm audit --json --audit-level=low` reported zero
vulnerabilities in web, checker and E2E. Trivy 0.74.0, using freshly downloaded vulnerability
and Java databases, scanned `docker save` archives of the four images selected by the running
Compose stack: `covenant-app`, `covenant-checker`, `postgres:18.6-alpine` and
`axllent/mailpit:v1.31.2`. The scanner ran against the archives without access to the Docker
socket. JSON reports are in `/private/tmp/covenant-vuln-20260924/` on the verification host;
that temporary path is not a durable artifact.

| Image | OS packages | Language packages |
| --- | --- | --- |
| App | 44 MEDIUM, 4 LOW (15 MEDIUM with listed fixes) | 2 HIGH in SCRAM, 2 MEDIUM in lz4-java and commons-configuration2 (all with listed fixes) |
| Checker | 0 | 4 HIGH, 5 MEDIUM, all in the base image's global npm CLI (all with listed fixes) |
| Postgres | 0 | `gosu` Go standard library: 1 CRITICAL, 21 HIGH, 21 MEDIUM, 2 LOW, 1 UNKNOWN (all with listed fixes) |
| Mailpit | 0 | 1 UNKNOWN in bundled x/crypto/openpgp (no listed fix) |

The app image contained 195 detected Java packages, including the deployed runtime jars.
`scram-client` 3.2 is transitive through `r2dbc-postgresql` 1.1.2.RELEASE. The checker findings
are in `/usr/local/lib/node_modules/npm/`, not `/checker/node_modules/`; `npm audit` of the
workspace therefore does not include them. The Postgres findings identify packages in its
startup helper, not demonstrated reachable vulnerabilities in the database service. This
baseline scan did not inspect Gradle build/test-only dependencies, image configuration, secrets
or runtime exploitability.

## Security follow-up (2026-09-24)

The server now constrains the vulnerable runtime transitives to SCRAM 3.3, lz4-java 1.11.1 and
commons-configuration2 2.15.0. Both Temurin base digests were refreshed. On arm64, the refreshed
JRE still contained 15 fixable MEDIUM findings in libexpat1, libsqlite3-0 and perl-base, so the
runtime stage upgrades them from signed Noble repositories and checks minimum fixed versions.
This avoids exact revision pins disappearing from live package indexes. Its final Trivy scan
reported **zero Java findings** and **29 MEDIUM / 4 LOW OS findings, none with a listed fix**. The checker runtime no
longer includes the unused global npm CLI and its bundled packages; its final image scan
reported **zero findings**. The three npm workspace audits remained clear.

Gradle strict dependency locking now records resolved modules in seven root/settings/core/server
project and buildscript lockfiles, including test classpaths and the Ktor/Kotlin/Detekt/Kover
plugin classpaths. The Foojay settings plugin resolves before buildscript locking; a shared
`foojayResolverVersion` property drives both its application and a locked root audit
configuration. Regenerate with
`./gradlew :verifySettingsPluginAudit :buildEnvironment :core:buildEnvironment :server:buildEnvironment :dependencies :core:dependencies :server:dependencies --write-locks`,
then review the diff; do not hand-edit generated locks. The server plugin graph initially exposed
HIGH Jackson and Plexus and MEDIUM Log4j findings. Script-classpath constraints now select
fixed versions; Trivy 0.74.0 scanned all seven locks with
`fs --scanners vuln --include-dev-deps` and reported zero advisories across 3 root, 1 settings,
34 root-plugin, 104 core, 2 core-plugin, 392 server and 61 server-plugin detected packages. CI
resolves the settings-plugin audit configuration, repeats the lockfile scan, uploads the full
JSON report and fails for HIGH or CRITICAL findings. The Docker build copies the locks before
resolving server dependencies. Lockfile scanning reports known package advisories; it does not
prove reachability or inventory Gradle's own distribution internals.

The Postgres `gosu` findings remain visible in a package-presence scan. Upstream's
[gosu security guidance](https://github.com/tianon/gosu/security) calls for vulnerable
function checks; the pinned image invokes `gosu` only during startup to drop privileges,
and binary symbol inspection found no affected TLS, HTTP, archive or Windows call paths.
The current upstream Postgres image still ships the same `gosu` build, so changing its digest
would not clear the alerts. Mailpit's `GO-2026-5932` concerns
[`x/crypto/openpgp`](https://pkg.go.dev/vuln/GO-2026-5932); binary inspection found no OpenPGP
symbols in the pinned, current Mailpit release. These are **reachability assessments, not proof
that every reported issue is harmless**. Keep the image pins and revisit the assessments when
upstream images or advisory details change.

Verification on the rebuilt local stack: the full Gradle build passed (527 server tests,
detekt, coverage and alignment gates), both app and checker images built, `/api/v1/ready`
returned OK, all seven sample documents passed check-only validation, and all 87 Playwright
journeys passed. Compose retained the existing Postgres and Mailpit containers and data volume.

## Guava and snappy-java advisory floors (2026-10-27)

A Trivy database update mid-evening turned the scan red on `master` with five HIGH findings that
the very same PRs had passed twenty minutes earlier: `com.google.guava:guava` (CVE-2026-102554,
DoS) at 33.6.0-jre on the server runtime, 32.1.3-**android** on its test-compile classpath and
32.1.2-jre on the Ktor plugin's script classpath, plus `org.xerial.snappy:snappy-java` 1.1.10.7
(CVE-2026-93451, CVE-2026-108106 HIGH and CVE-2026-116590 MEDIUM). Both are transitive and neither
is called from server code — guava arrives through openapi-diff/swagger-parser and the Jib
integration, snappy is one of the codecs `kafka-clients` deliberately keeps. Catalog constraints
plus one script-classpath constraint select guava **33.7.2-jre** and snappy **1.1.10.9**, the
first fixed releases, so no direct dependency is dragged forward. Guava's own annotation-only
transitives follow its POM (`error_prone_annotations` 2.50.0, `failureaccess` 1.0.3,
`j2objc-annotations` 3.1, and `checker-qual` replaced by `jspecify` 1.0.1); the constraint also
lifts the test-compile classpath off the `-android` flavour, which was never right for a server.

Two traps this exposed, both of which will recur on the next security pin:

- **Trivy reports Guava's fixed version as a bare `33.7.2`, which is not a published coordinate.**
  Every Guava release carries a `-jre`/`-android` flavour suffix. Read the real version from
  `https://repo1.maven.org/maven2/com/google/guava/guava/maven-metadata.xml`; the
  `search.maven.org` index lags badly and reported neither this release nor snappy 1.1.10.9.
- **`--write-locks` and `--write-verification-metadata sha256` must be passed in the SAME
  invocation** when a constraint introduces a version the verification file has never seen.
  Alone, each fails on the other's safeguard: the lock writer is refused by dependency
  verification ("Dependency verification failed for configuration 'classpath'"), and the metadata
  writer is refused by strict locking ("Component is the target of multiple version constraints
  with conflicting requirements: 32.1.2-jre - from lock file"). The separate steps above are
  correct only when a version already present in the catalog moves.

Verification: both writers run from an empty `GRADLE_USER_HOME` (cold, so parent POMs are
captured), the accepted file revalidated from a second empty home with
`--dependency-verification strict`, and the pinned Trivy 0.74.0 image rerun over all seven
lockfiles with the CI command — **zero advisories of any severity**.

## Buildscript advisory follow-up (2026-09-26)

The next CI scan reported CVE-2026-84939 in the root plugin classpath's transitive
`org.freemarker:freemarker` 2.3.32. A root buildscript constraint selects Apache FreeMarker
2.3.35, and the regenerated root buildscript lockfile records that version. This is a
build-time dependency; it is not packaged in the application runtime.


## Integrity verification (2026-10-14)

`gradle/verification-metadata.xml` pins SHA-256 checksums of resolved external artifacts and their
POM/module metadata. Normal builds automatically enforce it; CI and the server Docker build also
pass `--dependency-verification strict` explicitly. CI requires the verification file and all seven
lockfiles and rejects a build that changes them. Lockfiles pin versions, verification pins bytes,
and the existing advisory scan checks known vulnerabilities; all three checks remain necessary.
No lenient/off mode or broad trusted-artifact exclusions are permitted in ordinary builds.
The Ktor build plugin requests an open commons-lang3 range, so a strict buildscript constraint
retains the previously reviewed 3.20.0 while regenerating locks.

To change dependencies, review declarations and regenerate locks with the inventory command
above. Generate new verification entries from an empty dependency cache: a warm cache can omit
parent POMs required by clean CI or Docker builds. For example:

```sh
COVENANT_VERIFY_HOME=$(mktemp -d)
GRADLE_USER_HOME="$COVENANT_VERIFY_HOME" ./gradlew \
  :verifySettingsPluginAudit :buildEnvironment :core:buildEnvironment :server:buildEnvironment \
  :dependencies :core:dependencies :server:dependencies build :server:installDist \
  --write-verification-metadata sha256 --no-daemon
```

Review the generated checksum diff and its provenance before accepting it. The initial inventory
was generated from an empty Gradle home; checksum pinning detects later changes to accepted bytes
but does not independently authenticate publisher identity. Missing metadata or a mismatch must be
investigated rather than accepted by rerunning the writer blindly. Validate the accepted file from
another empty Gradle home with the same commands, replacing the writer flag with
`--dependency-verification strict`. Include `buildEnvironment` and dependency-inventory tasks so
plugin graphs and parent/BOM metadata are exercised, as well as actual compilation, tests and packaging.
The wrapper distribution has its own SHA-256 in `gradle-wrapper.properties`; downloaded JDKs and
locally produced project artifacts are outside dependency verification.

`cd web && npm run lint:api` uses pinned Spectral libraries to enforce the server and checker
guideline profiles (plus the conformant fixture);
`npm run check:api` compares generated API types in memory against committed `schema.ts`.
These are separate CI gates and do not rewrite a developer's generated file during a check.

The API linter supports the checked-in YAML profile shape and fails closed on unsupported
inheritance, functions or configuration keys. The library runner avoids the CLI's unused globbing
and migration dependencies. An optional document path permits focused fixture checks; CI uses
only the three fixed repository documents. Both CI and image installation disable Scarf analytics.

The web workspace declares Spectral's AJV peer explicitly because its reviewed
`--legacy-peer-deps` install does not automatically install peers. Knip lists that indirect tooling
use in `ignoreDependencies`; it is unrelated to the bundled SPA runtime.


The 2026-10-14 hardening also refreshed the existing parent-compatible transitive patches for
brace-expansion, fast-uri, source-map-js and smol-toml in the three npm locks. Full and runtime
npm audits then reported zero vulnerabilities in each workspace. No existing direct dependency major or
runtime pin changed; the coordinated migrations in BACKLOG.md remain deferred.


Hardening verification: a second empty Gradle home passed strict inventory resolution and a clean
full build; the final reviewed build passed 560 backend tests, detekt, dependency alignment,
OpenAPI coverage and the raised 97% line floor (actual 97.26%; branches 77.41%, floor 77%).
The frontend passed 667 tests and coverage, plus eight API-tooling tests; the checker passed
55 tests and coverage. Both images built; the app Docker build enforced strict Gradle verification. The rebuilt
Compose stack passed all 87 Playwright journeys and seven check-only sample documents, and
its existing PostgreSQL volume was preserved. An isolated production database/container proved
health/readiness 200 with proxy trust disabled, normal-route 301 redirects, and readiness 503
with liveness 200 during a database outage. Readiness recovered before those isolated resources
were removed. Deployment/tag publication is a separate step from this local verification.


The final fresh Trivy database also identified nine HIGH inventory findings (five unique advisories)
plus three MEDIUM and one LOW in the existing Jackson 2.22.2 and lz4-java 1.11.1 artifacts.
The patched Jackson 2.22.3 BOM and buildscript constraints cover parser/databind denial-of-service
fixes (CVE-2026-89407, CVE-2026-89425, CVE-2026-91776, CVE-2026-91777); lz4-java 1.11.4 covers
native-library extraction and compression fixes (CVE-2026-106449 through CVE-2026-106453).
These are patch updates within the existing Jackson 2 and LZ4 families, with no Jackson 3 migration.
See the [Jackson core advisory](https://github.com/advisories/GHSA-p6pp-m3f8-5c89),
[Jackson databind advisory](https://github.com/FasterXML/jackson-databind/security/advisories/GHSA-wv8q-qhhj-9h54)
and [LZ4 advisory](https://github.com/advisories/GHSA-mcr4-qmvw-px4g).

After these patches, the same fresh Trivy database reported **zero findings across all seven
Gradle inventories**. The patched backend suite retained all 560 passing tests and the strict
build accepted the updated checksum file.

The final patched Compose image again passed all 87 Playwright journeys and all seven sample
checks. Production probe behavior and scoped-outage recovery were rechecked on that image,
and the isolated verification database/container were removed afterward.

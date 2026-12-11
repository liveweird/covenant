---
name: run-stack
description: How to run, package, and deploy the covenant stack — docker compose, local dev (gradle + vite), local Kubernetes (OrbStack), installDist packaging, and JVM memory tuning.
---

# Running, packaging, and deploying the covenant stack

## Packaging

Package the server for deployment with `./gradlew :server:installDist` (output under `server/build/install/server/`, launcher `bin/server`). **Do not use `:server:buildFatJar`** — the shadow plugin collapses the duplicate `META-INF/services/org.flywaydb.core.extensibility.Plugin` descriptors and the fat JAR NPEs at startup inside Flyway's plugin registry. `server/build.gradle.kts` now disables the Shadow artifact tasks (`shadowJar`, `startShadowScripts`, `shadowDistTar`, `shadowDistZip`, which Shadow's application integration had put on `assemble`) and fails `buildFatJar`/`runFatJar`/`runShadow`/`assembleShadowDist`/`installShadowDist` with that reason, so a plain `build` no longer leaves a broken `server-all.jar` and `server-shadow-*.tar/zip` beside the real distribution. `installDist` keeps each dependency JAR separate, so Flyway's `ServiceLoader` discovery works exactly as under `:server:run`.

## JVM footprint tuning

JVM footprint tuning is baked into the `application {}` block in `server/build.gradle.kts` via `applicationDefaultJvmArgs` = `-XX:+UseSerialGC -Xmx256m -XX:TieredStopAtLevel=1`, so it flows into both `bin/server` (→ Docker image) and `:server:run` (the Gradle `test` task is unaffected). Measured (in Lettuce, the same stack) on a 512 MiB Linux container: baseline G1 drifts **~345→410 MiB RSS** as it grows its heap, vs a steady, deterministic **~270 MiB** with these flags (**~25% lower and predictable**); startup is ~1.6 s either way, so the win is memory, not startup. SerialGC removes G1's per-heap overhead (~75 MiB); `-Xmx256m` caps a heap that holds no large caches (drop to `192m` to trim ~25 MiB more); C1-only (`TieredStopAtLevel=1`) trims code-cache + C2-compiler memory (~50 MiB) at the cost of peak CPU-bound throughput (irrelevant here — **remove that flag if the service ever runs hot**). Override per-deploy with `JAVA_OPTS`/`SERVER_OPTS` (the launcher appends both). Container ceilings match: `mem_limit: 512m` in `docker-compose.yaml`, `resources.limits.memory: 512Mi` (request `320Mi`) in `k8s/app-deployment.yaml`. This was evaluated (in Lettuce) instead of a GraalVM native-image migration, which the reflection/ServiceLoader-heavy stack (Ktor config modules, Flyway, Exposed, OTel, Logback, java-jwt) makes costly for little benefit on a long-running internal service.

## Running the full stack

Two ways to run, sharing the same `docker-compose.yaml`. All ports deliberately avoid Lettuce's (8080/5432/5173/8025) and Toadie's (8081/5433/5174/8026), so the three stacks can run side by side on one machine; host ports bind to 127.0.0.1:

- **One command (clone & run / demo):** `docker compose up --build` builds the SPA, the server and the checker sidecar, starts PostgreSQL, runs Flyway on boot, and serves everything at `http://localhost:8082` (Swagger at `/openapi`; sign in as `admin@covenant.local` / `changeme`; Mailpit at `http://localhost:8027`). The checker sits on the `checker-net` internal network only — no host port, no route out (`docker compose exec checker wget -qO- https://example.com` must FAIL; `docker compose exec app wget -qO- http://checker:9090/healthz` must answer). Tear down with `docker compose down` (add `-v` to drop the DB volume).
- **Local development (hot reload):** in separate terminals, run `docker compose up postgres mailpit` (Postgres host port **5434** → in-container 5432), `cd checker && npm run dev` (source checker on **9090**), `CHECKER_URL=http://localhost:9090 ./gradlew :server:run`, and `cd web && npm run dev` (Vite on **5175**, proxying `/api` → **8082**). The Compose checker has no host port, so it cannot serve a host-run JVM. Without a reachable checker the server still runs; contract checks carry a `CHECKER_UNAVAILABLE` finding.

- **Local Kubernetes (OrbStack):** give each local build a unique tag, for example `COVENANT_IMAGE_TAG="dev-$(git rev-parse --short=12 HEAD)-$(date +%s)"`, then run `docker build -t "covenant-app:${COVENANT_IMAGE_TAG}" .` and `docker build -t "covenant-checker:${COVENANT_IMAGE_TAG}" -f checker/Dockerfile .`. Create the `covenant` namespace and `covenant-secrets` Secret (command in `k8s/secret.yaml`), then run `./k8s/apply-local.sh "$COVENANT_IMAGE_TAG"`. The script renders both deployments with that tag *before* applying any resource and deliberately excludes the Secret template. The checked-in `:local-build` names are render placeholders; never apply the directory directly. Unique tags make `imagePullPolicy: IfNotPresent` deterministic while OrbStack's cluster shares Docker's image store, so no push is needed. Everything lives in the dedicated namespace so it coexists with Lettuce and Toadie. The checker remains behind a ClusterIP service and a `NetworkPolicy` allowing ingress from the app pod only and no egress at all, the k8s twin of the compose internal network. PostgreSQL uses an exact version and multi-platform manifest digest, its argv-list exec probe also serves as the readiness gate, and the app service is `type: LoadBalancer` (or use `kubectl -n covenant port-forward svc/app 8082:8082`). **Teardown:** retain database data by scaling the three deployments to zero, or delete the deployments, services and NetworkPolicy explicitly while leaving the `postgres-data` PVC intact. Delete that PVC only when its data is no longer needed; the `local-path` storageclass reclaim policy deletes the backing volume. **Secrets:** the deployments consume the `covenant-secrets` Secret via `secretKeyRef` (`JWT_SECRET`, `POSTGRES_USER`/`POSTGRES_PASSWORD`, `ADMIN_INITIAL_PASSWORD`, the optional `CHECKER_TOKEN`); `k8s/secret.yaml` is a placeholder **template** — applying it verbatim fail-closes at startup (the placeholder JWT value is on the burned list in `plugins/Security.kt`). The app deployment runs production mode (`KTOR_DEVELOPMENT=false`, `HTTP_BEHIND_PROXY=true` — it expects a TLS-terminating ingress that overwrites `X-Forwarded-Host` and `X-Forwarded-Proto`, appends the actual client IP to `X-Forwarded-For`, and restricts direct app access); for throwaway plain-HTTP local-cluster testing, flip `KTOR_DEVELOPMENT` to `"true"` in `k8s/app-deployment.yaml`.

The root `Dockerfile` is a 3-stage build: (1) Node 24.21.0 builds `web/dist` (`npm ci --legacy-peer-deps`), (2) Temurin 21.0.12+8 JDK on Ubuntu 24.04 Noble runs `:server:installDist` with the committed Gradle project/plugin locks and checksum verification (`--dependency-verification strict`), (3) the matching Temurin JRE bundles the install image **and** the built SPA, sets `WEB_STATIC_DIR=/app/web` and `KTOR_DEVELOPMENT=false`, and runs `bin/server`. The runtime stage upgrades libexpat1, libsqlite3-0 and perl-base from Noble's signed repositories and enforces fixed-version floors until the Temurin image includes them. Every external base uses an exact tag and reviewed multi-platform manifest digest; naming Noble explicitly avoids the default Temurin tag moving the base OS to Ubuntu 26.04. The local mise identifier `temurin-21.0.12+101.0.LTS` maps to Adoptium's 21.0.12.1+1 CSPU; mise's `+101` spelling is its catalog encoding of the upstream `.1+1` version. The official Temurin container repository had not published that CSPU when these pins were reviewed, so the Docker bases remain on the newest container release actually available and runtime-probed, 21.0.12+8; update both JDK and JRE together once the CSPU images exist. The `app` Compose service points the `POSTGRES_*` env vars at the `postgres` service host (`postgres:5432` in-network), `CHECKER_URL` at `http://checker:9090`, and waits on both healthchecks. Compose, Kubernetes and Testcontainers share PostgreSQL 18.7-alpine3.24's reviewed multi-platform digest; The Compose manifest pins Mailpit to an exact release and reviewed multi-platform digest. `checker/Dockerfile` is a 2-stage Node build (npm ci → tsc → `npm prune --omit=dev`; the runtime drops the unused global npm CLI and runs as `node` with a read-only root filesystem). `.dockerignore` keeps build outputs / `node_modules` (web, checker, e2e) out of the build context; `.git` is **included** on purpose — the SPA build stage reads the commit sha/timestamp from it for the version stamp (see "Build version stamp" in `web/CLAUDE.md`). Note the volume mount: postgres 18+ images keep data in a versioned subdir of `/var/lib/postgresql`, so the compose volume mounts that path (the pre-18 `/var/lib/postgresql/data` path makes the container unhealthy).


The public `/api/v1/health` and `/api/v1/ready` routes are exempt from HTTPS redirect so
container-local probes work even with `HTTP_BEHIND_PROXY=false`. Other production HTTP routes
still redirect. The image healthcheck requires status 200; Kubernetes includes a bounded startup
probe and gives readiness four seconds for the application's three-second database budget.

## Okta single sign-on

Register a dedicated OIDC Web Application as described in the [README](../../../README.md#sign-in-with-okta).
Set the sign-in and sign-out redirect URIs to the deployed Covenant origin, using HTTPS in
production. Approve an existing regular user's email in Covenant and assign that user to the
Okta application before testing. The provider must supply a verified email in its ID token.

- **Compose:** supply the `SSO_*` environment settings through the operator environment and
  recreate the app service. The checked-in demo starts with SSO disabled. Use the
  [isolated browser-test overlay](../../../e2e/README.md#optional-okta-sign-in-journeys) for a
  credential-free test. The test provider belongs only on that disposable stack.
- **Kubernetes:** supply the non-secret `SSO_*` settings in the optional `covenant-sso-config`
  ConfigMap in the `covenant` namespace. Add the `SSO_CLIENT_SECRET` key to the existing
  `covenant-secrets` Secret through the deployment's secret management. Restart the app after
  configuration changes. The ingress must pass the public host and scheme and avoid recording
  the callback query string in access logs.

Confirm that `GET /api/v1/login/options` lists the expected provider label. In a fresh
browser, verify that an assigned, approved user can open a protected Covenant URL, sign in
at Okta, return to that URL and sign out. Verify administrator password access as well.

For operational rollback, set `SSO_ENABLED=false` and restart the app. Existing password
sessions continue; SSO sessions are rejected while the provider is disabled. Plan password
access for any passwordless accounts that still need to sign in. Schema migrations are
forward-only; a binary predating support for passwordless rows needs a separate rollback plan
once those rows exist.

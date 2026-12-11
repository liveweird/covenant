### Observability

`plugins/OpenTelemetry.kt` installs `KtorServerTelemetry` and obtains the SDK via `getOpenTelemetry("covenant")` from the `core` module. `plugins/Monitoring.kt` separately installs Dropwizard metrics (logged via SLF4J every 10s) and the `CallId` plugin using `X-Request-Id` (client-supplied ids are honored only when ≤64 URL-safe chars — they reach logs and OTel attributes, so junk is ignored rather than propagated). The SDK is also wired for **logs**: a Logback `OpenTelemetryAppender` (`server/src/main/resources/logback.xml`, the sole root appender — re-adding STDOUT would double every line, since the interim `console` logs exporter already prints to System.out) bridges every SLF4J log into the OTel logs SDK, and `configureOpenTelemetry` (`plugins/OpenTelemetry.kt`) installs the appender (flushing the pre-install boot-log buffer) while `getOpenTelemetry` (`core/.../OpenTelemetry.kt`) sets the interim exporter to `console`. Defaults are set via `addPropertiesSupplier` (the lowest-precedence config tier) **on purpose**, so the sink can be redirected to a collector by env alone with no code change — set `OTEL_LOGS_EXPORTER=otlp` + `OTEL_EXPORTER_OTLP_ENDPOINT` (the `opentelemetry-exporter-otlp` dep is already on the classpath); `OTEL_TRACES_EXPORTER` likewise. Metrics and traces exporters default to `none` (`otel.metrics.exporter`/`otel.traces.exporter`). **Convention for non-fatal "this should never happen" events:** emit a WARN with the `SHOULD_NEVER_HAPPEN` marker (`MarkerFactory.getMarker`) plus key/value attributes — they flow through the appender to OTel. Reserve it for branches that are genuinely unreachable by ordinary requests (no current usage — Lettuce's history shows how easily an "unreachable" branch turns out to be a routine denial path).

**Audit trail.** Security-relevant events are structured INFO logs on the dedicated `ch.nokillswit.audit` logger with the `AUDIT` marker, emitted via `audit("area.event", "key" to value, …)` (`audit/Audit.kt`) — they ride the same Logback→OTel pipeline, so shipping them to a collector/SIEM is env-only. Fields travel as SLF4J key/values, not in the message text (assert with `hasKeyValue` from `TestEnvironment.kt`). Emitted today:

- `login.success` / `login.failure` (with `reason`: unknown_email/wrong_password) / `login.lockout` (the throttle tripping) / `login.rejected_locked` (an attempt against a locked account) / `login.capacity_rejected` (an unseen identity cannot be admitted into the full throttle); login audits use `email` for ordinary identities and a fixed-size `emailDigest` for oversized submissions,
- `login.mfa_challenge` (email/userId — correct credentials, second factor pending) / `login.mfa_success` / `login.mfa_failure` (with `reason`: unknown_challenge/expired/wrong_code/too_many_attempts/user_gone/credential_changed) / `login.mfa_unavailable` (MFA enabled on a mail-less deployment → 503) / `login.mfa_capacity_rejected` (the pending challenge store is full → 429, no code sent) / `login.mfa_send_failed` (email/errorType),
- `logout`,
- `password_reset.requested` / `password_reset.unknown_email` / `password_reset.throttled` / `password_reset.capacity_rejected` (new identity at the full cooldown store, no worker started) / `password_reset.completed` (email/userId) / `password_reset.send_failed` (email/errorType — the email never left) / `password_reset.store_failed` (email/errorType — the email WAS delivered but the new hash was not stored, so the recipient holds a password that does not work) — the self-service reset trail; the async worker's events double as test barriers,
- `refresh.rejected` (with `reason`: invalid_or_expired/wrong_token_type/revoked/malformed/user_gone/credential_changed),
- `password.changed` (targetUserId/byUserId/selfChange) / `password.change_denied` (wrong or missing current password),
- `user.features_changed` (byUserId/targetUserId/featuresFrom/featuresTo — only on an actual change),
- `user.language_changed` (the per-user language — byUserId/targetUserId + `from`/`to` codes; emitted only on an actual change; `user.created` additionally carries `language` when non-default),
- `user.created` (byUserId/newUserId/email/roles — roles as STORED, i.e. the folded additional-roles set) / `user.updated` (name/email deltas, only when changed) / `user.roles_changed` (rolesFrom/rolesTo, both as stored) / `user.deleted` (byUserId/targetUserId),
- `contract.fetch_blocked` (byUserId/scheme/host — every SSRF-guard rejection on `POST …/contracts/fetch`; deliberately NOT the full URL, which may embed query-string tokens) / `contract.fetched` (same fields — every SUCCESSFUL outbound fetch: the server pulled a body from a public host on user command, so the trail records the successes, not only the refusals) — emitted by `POST /contracts/fetch` through `contracts/UrlFetch.kt`,
- `team.created` (byUserId/teamId/name/members — the initial roster size) / `team.updated` (byUserId/teamId/name) / `team.deleted` (byUserId/teamId) / `team.member_added` / `team.member_removed` (byUserId/teamId/targetUserId) — every team mutation; a rejected save emits nothing,
- `domain.created` (byUserId/domainId/name) / `domain.updated` / `domain.deleted` (byUserId/domainId), `system.created` (byUserId/systemId/domainId/name) / `system.updated` (same — `domainId` is the NEW domain on a move) / `system.deleted` (byUserId/systemId) — every registry mutation; a rejected save emits nothing,
- `contract.created` (byUserId/contractId/systemId/type/name/owner — owner as `TEAM:<id>`/`USER:<id>`) / `contract.updated` (byUserId/contractId/name) / `contract.owner_changed` (byUserId/contractId + `from`/`to` owners, ADMIN only) / `contract.deleted` (byUserId/contractId), `contract_version.created` (byUserId/contractId/versionId/version + `waivedFindings` — the count — when an `allowInvalid` save actually waived soft errors) / `contract_version.content_updated` (same fields) / `contract_version.transitioned` (+ `from`/`to`) / `contract_version.rechecked` / `contract_version.deleted` (byUserId/contractId/versionId/version), `contract_version.source_changed` (byUserId/contractId/versionId/version + `host` — the reference's host ONLY, never the URL, which may embed tokens; emitted only on an actual change) / `contract_version.synced` (byUserId/contractId/versionId/version/`waivedFindings` — every repo → Covenant pull, matched copy included), `contract.imported` (one per STORED import row — byUserId/contractId/versionId/version/`withFindings`; predictions and skipped rows emit nothing), and `checker.unavailable` (byUserId + `path` — the request whose check the sidecar missed; one per failed call, never the document) — every contract mutation; a rejected save (400/403/409) emits nothing but the denial,
- `environment.created` (byUserId/environmentId/systemId/name/`targets` — e.g. `http,kafka,postgres`) / `environment.updated` (same) / `environment.deleted` (byUserId/environmentId) — never a URL with credentials (validation forbids them) and never a password,
- `contract.tried_http` (byUserId/contractId/versionId/environmentId/host/method/pathTemplate + `status`/`durationMs`/`outcome=answered`, or `outcome=unreachable` when the 502 fires) — every HTTP try, answered or not; **never** the caller's headers, either body, the substituted path or the query string (any of which may carry a credential the user typed); tries are audit-only and never enter `contract_events`,
- `contract.tried_sql` (byUserId/contractId/versionId/environmentId/host/dataset — the quoted relation — + `rowCount`/`durationMs`/`outcome=sampled|dataset_missing`, or `outcome=failed` when the 502 fires) — every SQL try; never a cell value,
- `contract.tried_kafka_publish` (byUserId/contractId/versionId/environmentId/bootstrap/topic + `partition`/`offset`/`outcome=published`, or `outcome=failed`) / `contract.tried_kafka_read` (same prefix + `count`/`outcome=read`, or `failed`) — every Kafka try; never a payload, key or header value,
- `contract.observed_http` (byUserId/environmentId/host/method + `status`/`durationMs`/`outcome=answered`, or `outcome=unreachable`) — the inference engine's HTTP observe leg (`contracts/infer/`, release 0.8.0; no contractId — nothing is stored yet); never the path, query, headers or bodies,
- `contract.observed_kafka` (byUserId/environmentId/bootstrap/topic + `count`/`outcome=read`, or `failed`) — the Kafka observe leg; never a payload,
- `contract.observed_sql` (byUserId/environmentId/host + `relation` — the quoted identifier, null when listing — + `columnCount`/`outcome=described`, or `count`/`outcome=listed`, or `outcome=failed`) — the SQL observe leg; never a cell,
- `contract.subscribed` / `contract.unsubscribed` (byUserId/contractId) and `notification.deleted` (byUserId/notificationId) — following and the one destructive notification action; seen/unseen/seen-all are view state and deliberately unaudited (Toadie's drag-PUT exception),
- `authz.denied` (every 403, from the `ForbiddenException` handler in `plugins/ErrorHandling.kt`, with method/path/byUserId/detail).

**OIDC sign-in.** `login.sso_success` records the account ID and whether the identity was
existing, linked or newly created. `login.sso_failure` records a bounded reason and, when
available, the affected account or provider identity. `user.sso_linked` records the account
and issuer host. `user.sso_unlinked` records the acting administrator, target account and
issuer host. Changes to first-link email approval emit `user.sso_email_approval_changed`.
SSO logout records the local outcome without recording the provider URL.
`password_reset.sso_only` records a skipped reset for a passwordless account; the HTTP response
is the same accepted response as for an ordinary request.
OAuth codes, attempt state, the handoff code, the client secret and provider tokens are omitted
from audit records. The callback query string is also redacted from tracing.

**Two trails, on purpose.** The `audit(...)` events above are the SECURITY log: structured, field-poor, shipped to a collector/SIEM, covering denials and every mutation. The contract's **change history** (`contract_events`, the `EventLogTable` clone — see `.claude/docs/persistence.md`) is the PRODUCT feature: user-facing, per contract, structural (which version, which lifecycle transition, which owner — never the document text), read back through `GET /api/v1/contracts/{id}/events` (paged, newest first) and rendered in the viewer's language (rendered by the SPA's `components/ContractHistory.tsx` on the contract page — one localized sentence per event, newest first, paged). A THIRD trail joined in milestone 3: the followers' **in-app notifications** (`notifications`, V14) — per-recipient, structural like the history, minted by `contracts/ContractActivity.record` in the same call that appends the event (notifications first, then the event — Lettuce's order). All three are written side by side in the same route handler and none replaces another — a contract mutation extends all of them through that one chokepoint, and a new history-bearing feature should say so here. The inference engine's observe legs (release 0.8.0) join the try-it family in staying audit-only: an observation is not a change to anything (no contract even exists yet, in the new-contract flow), so it reaches the SECURITY trail alone, never `contract_events` and never a notification.

Field-naming convention: the acting caller is `byUserId` everywhere except the auth lifecycle events (`login.*`, `logout`, `refresh.rejected`), where `userId` identifies the account being authenticated.

Never log secrets (passwords, tokens); emails/ids are fine. When adding a security-relevant mutation or denial path, emit an `audit(...)` event alongside it and extend this list in the same change (Toadie's one sanctioned exception was a per-user view-state PUT written on every drag — pure view state may stay unaudited, with a documented justification) — in Lettuce this catalog grows to every user/team/content mutation, and the convention transfers wholesale. Tested in `AuditTest` via a Logback `ListAppender` on the audit logger (the shared `LogCapture` helper in `TestEnvironment.kt`).

**Health probes** (`plugins/Health.kt`): `GET /api/v1/health` answers `{status: ok}` whenever the process serves requests (the image's `HEALTHCHECK`, the compose healthcheck and the k8s liveness probe); `GET /api/v1/ready` additionally round-trips the database (one `SELECT` on `users`, 3 s budget) and answers a `503` problem while it fails (the k8s readiness probe and the e2e global setup wait on it). Both are public and unaudited — they are called every few seconds and disclose nothing. Tests: `HealthTest` (the `ReadinessProbeKey` seam swaps the database probe for a failing one).

**Release-line policies (0.9.0).** A changed policy emits `contract.release_line_updated` with
actor, contract and major-line identifiers, and records `RELEASE_LINE_UPDATED` through
`ContractActivity` for history and follower notifications. Unchanged replacement PUTs are
no-ops. Automatic recommendation changes caused by a version transition accompany that
version's existing transition event; they do not introduce a second user action.

### Scheduled lifecycle notifications

Release-line deadline reminders are structural `RELEASE_LINE_DEPRECATION_DUE` and
`RELEASE_LINE_SUPPORT_END_DUE` notifications with `contractName`, `major`, `deadline`, and
`stage`. The SPA translates the stage in the recipient's UI language. They have no actor and
do not append user-action history. Policy changes still use `RELEASE_LINE_UPDATED`; events
record date/replacement facts without copying migration-guide text. Reminder scan/line failures
log warnings and remain retryable. See `release-lines.md` for atomic deduplication and UTC rules.

**Registry synchronization (1.0.0).** Explicit source linking/import emits `toadie_registry.synced`
and detachment emits `toadie_registry.detached`, with actor and registry/source identifiers.
Automatic metadata or source-status changes emit `toadie_registry.reconciled` without a user
actor after successful publication commits; unchanged records emit nothing. Preview and candidate reads remain
read-only and unaudited. No property values, descriptions, upstream documents or credentials
belong in these logs. These operations do not change contract ownership or lifecycle and do
not append contract product history or follower notifications.

**Entity resolver link clearing (1.3.0).** Retargeting a connection at another `api_blueprint`
drops the contract links it carried, because a link row records no blueprint of its own and its
stored identifier would otherwise answer lookups for the new blueprint. The PUT emits
`toadie_connection.links_cleared` (`byUserId`, `connectionId`, `linkCount`) beside the ordinary
`toadie_connection.updated`, and only when rows were actually removed — a relation-name, registry
or adoption edit still rescans the snapshot but clears nothing and logs nothing extra. Counts only:
no entity identifiers, titles or contract names. The resolver read itself
(`GET /api/v1/toadie-links`) is unaudited like every other catalog read.


**Hardening log policy:** Flyway logs a JDBC target with userinfo, query parameters and semicolon
parameters removed. Logout parsing/token failures, MFA delivery failures and password-reset failures log only the
exception type; delivery-failure audit events record `errorType`, never the exception message.
Generic request-failure logs omit the query string, whose values may contain credentials. Exception text can
contain token claims, credentials or delivery content and must not become a security audit field.
The public health/readiness routes run over pod-local HTTP in production as well as behind TLS
termination. Kubernetes has a startup probe, a 4-second readiness timeout (above the app's
3-second database budget) and six failed readiness attempts before removing the pod from service.
Docker's healthcheck requires an actual 200 response instead of accepting a redirect as healthy.

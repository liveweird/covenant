
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(ktorLibs.plugins.ktor)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kover)
    alias(libs.plugins.detekt)
}

buildscript {
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
    dependencies {
        constraints {
            // Ktor's Gradle plugin loads these via its Shadow and Jib integrations during the
            // build. Keep the script classpath above the reviewed advisory floors too.
            classpath("com.fasterxml.jackson.core:jackson-core:2.23.0")
            classpath("com.fasterxml.jackson.core:jackson-databind:2.23.0")
            classpath("com.fasterxml.jackson.core:jackson-annotations:2.23")
            classpath("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.23.0")
            classpath("org.apache.logging.log4j:log4j-api:2.26.1")
            classpath("org.apache.logging.log4j:log4j-core:2.26.1")
            classpath("org.codehaus.plexus:plexus-utils:4.3.0")
            // Guava rides the Ktor plugin's own classpath; keep it above the same advisory floor.
            classpath("com.google.guava:guava:33.8.0-jre")
            // Ktor requests an open commons-lang3 range. Keep regeneration on the reviewed lock version.
            classpath("org.apache.commons:commons-lang3") { version { strictly("3.20.0") } }
        }
    }
}


application {
    mainClass = "io.ktor.server.netty.EngineMain"
    // Footprint tuning for this small, I/O-bound, low-traffic service. Baked into the installDist
    // launcher (bin/server → the Docker image) and `:server:run`; `test` is unaffected. Measured
    // (in Lettuce, the same stack) on a 512 MiB Linux container: baseline G1 drifts ~345→410 MiB
    // RSS as it grows its heap; this config sits at a steady ~270 MiB — ~25% lower and
    // predictable. Startup is ~1.6 s either way; the win is memory, not startup.
    //   - UseSerialGC        : G1's concurrent threads + region metadata are pure overhead for a
    //                          small heap / few cores; SerialGC alone saved ~75 MiB here.
    //   - Xmx256m            : the app holds no large caches; 256 MiB is comfortable headroom for
    //                          light bursts (drop to 192m to trim ~25 MiB more if traffic stays low).
    //   - TieredStopAtLevel=1: C1-only JIT — trims code-cache + C2-compiler memory (~50 MiB here).
    //                          Peak CPU-bound throughput is lower, which is irrelevant for an
    //                          I/O-bound tool; REMOVE this flag if the service ever runs hot.
    // Override per-deployment with the JAVA_OPTS / SERVER_OPTS env vars (the launcher appends both).
    applicationDefaultJvmArgs = listOf(
        "-XX:+UseSerialGC",
        "-Xmx256m",
        "-XX:TieredStopAtLevel=1",
    )
}

// Ktor's plugin applies Shadow, and Shadow's application integration puts shadowJar,
// startShadowScripts, shadowDistTar and shadowDistZip on `assemble` — so a plain `./gradlew build`
// produced ~240 MiB of fat-JAR artifacts (server-all.jar plus server-shadow-*.tar/zip) beside the
// real installDist output in server/build/distributions. That artifact is not merely unused waste:
// Shadow collapses the duplicate META-INF/services/org.flywaydb.core.extensibility.Plugin
// descriptors, so the fat JAR NPEs at startup inside Flyway's plugin registry — the "never
// :server:buildFatJar" invariant in CLAUDE.md. A broken deployable sitting in the output directory,
// told apart from the working one only by the word "shadow" in its filename, is a deploy footgun,
// so take the artifact tasks off the build and fail the entry points rather than leaving the rule
// to memory. Package with :server:installDist (what the Dockerfile uses).
val fatJarArtifactTasks = setOf("shadowJar", "startShadowScripts", "shadowDistTar", "shadowDistZip")
val fatJarEntryPointTasks = setOf("buildFatJar", "runFatJar", "runShadow", "assembleShadowDist", "installShadowDist")

// Reading `tasks.names` registers nothing, and a rename upstream must not turn this guard into a
// silent no-op — the same fail-loudly stance as the "is this still needed?" checks below.
val unknownFatJarTasks = (fatJarArtifactTasks + fatJarEntryPointTasks) - tasks.names
check(unknownFatJarTasks.isEmpty()) {
    "Shadow/Ktor no longer registers $unknownFatJarTasks — re-check which tasks build the fat JAR " +
        "before trusting this guard."
}

tasks.matching { it.name in fatJarArtifactTasks }.configureEach { enabled = false }
tasks.matching { it.name in fatJarEntryPointTasks }.configureEach {
    val requested = name
    doFirst {
        error(
            "`:server:$requested` builds the fat JAR, which NPEs at startup inside Flyway's plugin " +
                "registry (Shadow merges away the duplicate ServiceLoader descriptors). Package " +
                "with `:server:installDist` instead.",
        )
    }
}

kotlin {
    jvmToolchain(21)
}

kover {
    reports {
        filters {
            excludes {
                // @Serializable data classes are wire shapes: kotlinx-serialization synthesizes one branch
                // per optional property (the default-value mask in the generated constructor and
                // serializer) that no test can meaningfully exercise — the reader's ~40 view DTOs alone
                // added a thousand such branches. Behavior never lives in them (services, validators and
                // renderers are plain classes and stay measured; a DTO's companion object stays measured
                // too, since the annotation sits on the class).
                annotatedBy("kotlinx.serialization.Serializable")
            }
        }
        verify {
            rule {
                // Line-coverage floor (actual 97.26% on 2026-10-14, measured with the @Serializable
                // exclusion above — the floors were 88/66 before it; re-measure with
                // `:server:koverXmlReport` and RAISE, never lower).
                minBound(97)
                // Branch-coverage floor (actual 77.41%, 2026-10-14). NOTE: `check` runs only
                // koverVerify — run `:server:koverXmlReport` for fresh actuals.
                minBound(77, coverageUnits = kotlinx.kover.gradle.plugin.dsl.CoverageUnit.BRANCH)
            }
        }
    }
}

tasks.named("check") {
    dependsOn(tasks.named("koverVerify"))
}

// Static analysis (plain rule sets only — no type resolution). Rule tuning lives in
// config/detekt/detekt.yml; the task rides `check`, so `build` gates on it.
detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
}
dependencies {
    constraints {
        // Security floors for vulnerable runtime transitives. Keep these as constraints because
        // server code does not consume their APIs directly; see the catalog notes for provenance.
        implementation(libs.scram.client)
        implementation(libs.scram.common)
        implementation(libs.lz4.java)
        implementation(libs.commons.configuration)
        implementation(libs.guava)
        implementation(libs.snappy.java)
    }
    implementation(project(":core"))
    implementation(ktorLibs.serialization.kotlinx.json)
    implementation(ktorLibs.server.auth)
    implementation(ktorLibs.server.auth.jwt)
    implementation(ktorLibs.server.autoHeadResponse)
    implementation(ktorLibs.server.bodyLimit)
    implementation(ktorLibs.server.cachingHeaders)
    implementation(ktorLibs.server.callId)
    implementation(ktorLibs.server.callLogging)
    implementation(ktorLibs.server.compression)
    implementation(ktorLibs.server.config.yaml)
    implementation(ktorLibs.server.contentNegotiation)
    implementation(ktorLibs.server.core)
    implementation(ktorLibs.server.cors)
    implementation(ktorLibs.server.csrf)
    implementation(ktorLibs.server.defaultHeaders)
    implementation(ktorLibs.server.forwardedHeader)
    implementation(ktorLibs.server.hsts)
    implementation(ktorLibs.server.httpRedirect)
    implementation(ktorLibs.server.metrics)
    implementation(ktorLibs.server.netty)
    implementation(ktorLibs.server.rateLimit)
    implementation(ktorLibs.server.resources)
    implementation(ktorLibs.server.statusPages)
    implementation(ktorLibs.server.swagger)
    implementation(libs.angus.mail)
    implementation(libs.bcrypt)
    implementation(libs.exposed.core)
    implementation(libs.exposed.r2dbc)
    implementation(libs.r2dbc.pool)
    implementation(platform(libs.reactor.bom))
    implementation(libs.reactor.pool)
    implementation(libs.flyway.core)
    implementation(libs.flyway.database.postgresql)
    implementation(libs.logback.classic)
    implementation(libs.opentelemetry.logbackAppender)
    implementation(libs.postgresql)
    implementation(libs.r2dbc.postgresql)
    // Netty alignment — see the `netty` comment in gradle/libs.versions.toml: the BOM pins every
    // io.netty module to one version and the explicit reactor-netty wins over the driver's older
    // transitive request (Gradle picks the highest). Guarded by checkDependencyAlignment below.
    implementation(platform(libs.netty.bom))
    implementation(libs.reactor.netty.core)
    // kotlin-reflect rides in transitively (Ktor loads the config modules through it) at whatever
    // version Ktor/Exposed were built with; declaring it lets the Kotlin plugin align it with the
    // stdlib. Guarded by checkDependencyAlignment below.
    implementation(kotlin("reflect"))
    // Contract validation — see the `avro`/`jackson`/`swagger-parser` notes in the catalog. The
    // Jackson BOM pins the whole com.fasterxml.jackson family; Avro's codec jars are excluded
    // because Covenant only parses schemas.
    implementation(platform(libs.jackson.bom))
    implementation(libs.jackson.dataformat.yaml)
    implementation(libs.jackson.module.kotlin)
    implementation(libs.swagger.parser.v3)
    // Breaking-change detection between OpenAPI versions. The aggregator parser (+ its Swagger 2.0
    // converter) and the HTML renderer are dead weight here — see the `openapi-diff` catalog note.
    implementation(libs.openapi.diff.core) {
        exclude(group = "io.swagger.parser.v3", module = "swagger-parser")
        exclude(group = "io.swagger.parser.v3", module = "swagger-parser-v2-converter")
        exclude(group = "com.j2html")
    }
    implementation(libs.json.schema.validator)
    implementation(libs.avro) {
        exclude(group = "org.xerial.snappy")
        exclude(group = "org.tukaani")
        exclude(group = "com.github.luben")
        exclude(group = "org.apache.commons", module = "commons-compress")
    }
    // The try-it Kafka leg (contracts/tryit/KafkaTry.kt) — see the `kafka-clients` catalog note.
    implementation(libs.kafka.clients)
    // Server -> checker sidecar HTTP client (contracts/checks/CheckerClient.kt): the JDK engine
    // avoids a second Netty consumer on the runtime classpath.
    implementation(ktorLibs.client.core)
    implementation(ktorLibs.client.java)
    implementation(ktorLibs.client.contentNegotiation)

    testImplementation(kotlin("test"))
    testImplementation(ktorLibs.server.testHost)
    testImplementation(libs.swagger.request.validator.core)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.kafka)
}

// Every test-client interaction with /api/ is validated against the OpenAPI spec (see
// OpenApiConformance.kt). `-Dopenapi.conformance=warn|off` relaxes it for drift triage.
tasks.withType<Test> {
    systemProperty("openapi.conformance", System.getProperty("openapi.conformance", "fail"))
}

// The OpenAPI COVERAGE gate: OpenApiCoverage (test JVM shutdown hook) writes every declared
// (operation, status) pair the suite never exercised to gaps.txt — minus the statuses shared plugins
// produce for every route alike (400/401/413/415/429, pinned once each) and the unforceable 500/default.
// A non-empty file fails the task, but only when the WHOLE suite ran (a `--tests` filter legitimately
// leaves most of the spec unexercised).
tasks.test {
    val gapsFile = layout.buildDirectory.file("reports/openapi-conformance/gaps.txt")
    // `--tests` lands in the start parameter's task arguments (the filter's command-line patterns are
    // internal API); a filtered run is not the whole suite, so the gate stays quiet.
    val filtered = gradle.startParameter.taskRequests.any { request -> "--tests" in request.args }
    doLast {
        if (filtered || filter.includePatterns.isNotEmpty()) return@doLast
        val gaps = gapsFile.get().asFile.takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() } ?: emptyList()
        check(gaps.isEmpty()) {
            "OpenAPI coverage gate: ${gaps.size} declared (operation, status) pair(s) were never exercised by the suite — " +
                "add a test per declared status, or trim the spec to what the route can answer:\n  " + gaps.joinToString("\n  ")
        }
    }
}

// Fails the build when a dependency FAMILY that must move as one resolves to several versions on
// the server runtime classpath — the mixed Netty 4.1/4.2 set Ktor + reactor-netty produced, the
// OpenTelemetry incubator drifting from the SDK, kotlin-reflect lagging the stdlib, or a Jackson 2
// module drifting from the BOM (the catalog notes explain each pin). Docker-free, rides `check`
// like detekt.
val checkDependencyAlignment = tasks.register("checkDependencyAlignment") {
    group = "verification"
    description = "Asserts one version per aligned dependency family on the server runtime classpath."
    val runtimeClasspath = configurations.runtimeClasspath
    doLast {
        val ids = runtimeClasspath.get().resolvedConfiguration.resolvedArtifacts.map { it.moduleVersion.id }
        // The Reactor modules are the exception to one-version-per-family (reactor-core, reactor-pool
        // and reactor-netty legitimately carry different version numbers as ONE release train), so
        // they are checked against the Reactor BOM's own constraints instead — upstream's pairing
        // table. Read off the platform node of the resolution graph, so no extra artifact is fetched
        // and the documented `--write-locks` command records all it needs.
        val bomCoordinates = "io.projectreactor:reactor-bom"
        val bomNode = runtimeClasspath.get().incoming.resolutionResult.allComponents.singleOrNull {
            (it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)
                ?.let { id -> "${id.group}:${id.module}" == bomCoordinates } == true
        } ?: error("$bomCoordinates is not on the runtime classpath — is the Reactor check still needed?")
        val managed = bomNode.dependencies
            .filter { it.isConstraint }
            .mapNotNull { it.requested as? org.gradle.api.artifacts.component.ModuleComponentSelector }
            .associate { "${it.group}:${it.module}" to it.version }
        val reactorIds = ids.filter { it.group.startsWith("io.projectreactor") }
        check(reactorIds.isNotEmpty()) { "No io.projectreactor module on the runtime classpath — is the Reactor check still needed?" }
        val reactorDrift = reactorIds.mapNotNull { id ->
            when (val declared = managed["${id.group}:${id.name}"]) {
                null -> "${id.group}:${id.name}:${id.version} is not in reactor-bom"
                id.version -> null
                else -> "${id.group}:${id.name} resolved ${id.version}, reactor-bom declares $declared"
            }
        }
        if (reactorDrift.isEmpty()) {
            logger.lifecycle(
                "io.projectreactor aligned with reactor-bom ${libs.versions.reactor.bom.get()} (" +
                    reactorIds.joinToString { "${it.name} ${it.version}" } + ")",
            )
        }
        // family label -> (member predicate, version normalizer)
        val families = mapOf(
            "io.netty" to Pair({ g: String, _: String -> g == "io.netty" }, { v: String -> v }),
            // The alpha/incubator artifacts carry a "-alpha" suffix on the same version number.
            "io.opentelemetry" to Pair({ g: String, _: String -> g == "io.opentelemetry" }, { v: String -> v.removeSuffix("-alpha") }),
            // stdlib-jdk7/jdk8 are empty relocation jars since Kotlin 1.8 — only these two matter.
            "kotlin stdlib/reflect" to Pair(
                { g: String, n: String -> g == "org.jetbrains.kotlin" && (n == "kotlin-stdlib" || n == "kotlin-reflect") },
                { v: String -> v },
            ),
            // swagger-parser, Avro and networknt all ride Jackson 2; the BOM keeps every module together.
            // Since 2.22 jackson-annotations is versioned by MINOR only ("2.22" beside "2.22.1"), so the
            // family compares major.minor — a patch drift inside one minor is the BOM's business.
            "com.fasterxml.jackson" to Pair(
                { g: String, _: String -> g.startsWith("com.fasterxml.jackson") },
                { v: String -> v.split('.').take(2).joinToString(".") },
            ),
        )
        val drift = families.mapNotNull { (label, spec) ->
            val (member, normalize) = spec
            val versions = ids.filter { member(it.group, it.name) }.groupBy({ normalize(it.version) }, { it.name })
            if (versions.size == 1) {
                logger.lifecycle("$label aligned at ${versions.keys.single()} (${versions.values.single().size} modules)")
                null
            } else {
                "$label: " + versions.entries.joinToString("; ") { (v, names) -> "$v -> ${names.sorted()}" }
            }
        }
        // One Netty version is necessary but NOT sufficient: netty-bom pins EVERY io.netty module,
        // reactor-netty's included, so lifting `netty` alone silently runs reactor-netty against a
        // Netty it was never built on — single-version and therefore invisible to the family check
        // above. The catalog's `netty` note calls for keeping the two in step; this enforces it.
        // reactor-netty's pom requests are already on the graph, so no extra artifact is fetched.
        val reactorNettyNodes = runtimeClasspath.get().incoming.resolutionResult.allComponents.filter {
            (it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)?.group == "io.projectreactor.netty"
        }
        check(reactorNettyNodes.isNotEmpty()) { "No io.projectreactor.netty module on the runtime classpath — is the in-step check still needed?" }
        val declaredNetty = reactorNettyNodes
            .flatMap { it.dependencies }
            .filterNot { it.isConstraint }
            .mapNotNull { it.requested as? org.gradle.api.artifacts.component.ModuleComponentSelector }
            .filter { it.group == "io.netty" }
            .map { it.version }
            .toSortedSet()
        check(declaredNetty.isNotEmpty()) { "reactor-netty declares no io.netty dependency — has its packaging changed?" }
        val resolvedNetty = ids.filter { it.group == "io.netty" }.map { it.version }.toSortedSet()
        // Netty 4.2.22 fixes GHSA-q5q7-jv2r-2vfm. Reactor Netty's published releases still declare
        // 4.2.20. Keep this allowance tied to the exact reviewed release and remove it when Reactor
        // publishes a matching dependency. Mixed Netty families still fail the check above.
        val reviewedNettySecurityPair = declaredNetty == setOf("4.2.20.Final") &&
            resolvedNetty == setOf("4.2.22.Final") &&
            reactorNettyNodes.all { it.moduleVersion?.version == "1.3.9" }
        // A multi-version io.netty is already the family check's finding — do not report it twice.
        val nettyInStep = when {
            resolvedNetty.size != 1 -> emptyList()
            declaredNetty.size > 1 ->
                listOf("reactor-netty declares io.netty at ${declaredNetty.joinToString()} — expected one version")
            reviewedNettySecurityPair -> {
                logger.lifecycle("Netty 4.2.22.Final uses the reviewed security pairing with Reactor Netty 1.3.9")
                emptyList()
            }
            resolvedNetty.single() != declaredNetty.single() -> listOf(
                "io.netty resolved ${resolvedNetty.single()} but " +
                    reactorNettyNodes.joinToString { "${it.id}" } +
                    " was built on ${declaredNetty.single()} — keep `netty` in step with the reactor-netty line",
            )
            else -> {
                logger.lifecycle("io.netty in step with reactor-netty's declared ${declaredNetty.single()}")
                emptyList()
            }
        }
        val failures = drift + reactorDrift + nettyInStep
        check(failures.isEmpty()) { "Dependency families must align, including Reactor BOM constraints — " + failures.joinToString(" | ") }
        // Jackson 3 (tools.jackson) is a different Java package from com.fasterxml.jackson, so the
        // two can coexist without ever sharing a type. This branch is a TRIPWIRE, not a description
        // of today: flyway-core declares tools.jackson.core:jackson-databind `optional=true`, so
        // Gradle does not resolve it transitively and tools.jackson is absent from every lockfile —
        // verified 2026-10-25, and this message has never fired. It starts firing if Flyway makes
        // that dependency mandatory, or if anything else drags Jackson 3 in. Logged, not failed:
        // what matters is that OUR libraries stay on ONE line (networknt 3.x would put
        // JsonNode-incompatible trees next to swagger-parser's — see the catalog note), which the
        // family check above guards.
        val jackson3 = ids.filter { it.group.startsWith("tools.jackson") }.map { "${it.name}:${it.version}" }.sorted()
        if (jackson3.isNotEmpty()) logger.lifecycle("tools.jackson (Jackson 3, via Flyway) present alongside Jackson 2: $jackson3")
    }
}
tasks.named("check") { dependsOn(checkDependencyAlignment) }

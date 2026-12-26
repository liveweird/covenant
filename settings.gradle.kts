rootProject.name = "covenant"

pluginManagement {
    val foojayResolverVersion = providers.gradleProperty("foojayResolverVersion").get()
    plugins {
        id("org.gradle.toolchains.foojay-resolver-convention") version foojayResolverVersion
    }
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven {
            url = uri("https://plugins.gradle.org/m2")
            content {
                includeGroup("org.gradle.toolchains.foojay-resolver-convention")
                includeGroup("org.gradle.toolchains")
            }
        }
    }
    versionCatalogs {
        // Held at 3.6.2: since 3.6.3 the static-content route answers 400 to any path segment with an
        // encoded slash, so the SPA fallback no longer serves the public Toadie entity URLs
        // (`/toadie/api/team%2Fx`). Lift only once that route is served another way; the
        // toadie-resolver E2E spec covers it, PR CI does not.
        create("ktorLibs").from("io.ktor:ktor-version-catalog:3.6.2")
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention")
}
include(":core")
include(":server")

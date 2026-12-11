package ch.nokillswit

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins the Flyway checksum of every migration file. An APPLIED migration's bytes may never
 * change — comments included: Flyway validates stored checksums against the files at startup
 * (`validateOnMigrate`, the default), so any edit to an already-applied migration makes every
 * existing database refuse to boot with a checksum mismatch. This gate turns that silent
 * production-only failure into a red test: editing a listed file fails here, and the fix is
 * to revert the edit (a comment clarification belongs in `.claude/docs/persistence.md`), never
 * to update the pinned value. Adding a NEW migration adds one line — compute it with the same
 * algorithm below, or read it from `flyway_schema_history` after the first local run.
 */
class MigrationChecksumTest {
    private val pinned = mapOf(
        "V1__init.sql" to -1123925117,
        "V2__create_revoked_tokens.sql" to 794001362,
        "V3__seed_admin.sql" to 724751517,
        "V4__enable_unaccent_extension.sql" to 242547752,
        "V5__user_disabled_features.sql" to -466290471,
        "V6__create_teams.sql" to -354462531,
        "V7__create_domains.sql" to 1527503388,
        "V8__create_systems.sql" to -503567615,
        "V9__create_contracts.sql" to 1757262119,
        "V10__create_contract_versions.sql" to -928227664,
        "V11__create_contract_events.sql" to 1147817582,
        "V12__contract_version_source.sql" to -1247035387,
        "V13__create_contract_subscriptions.sql" to -1656044623,
        "V14__create_notifications.sql" to -2059319655,
        "V15__create_environments.sql" to -121549605,
        "V16__create_contract_release_lines.sql" to 1546691076,
        "V17__create_toadie_usage.sql" to -556852994,
        "V18__release_line_lifecycle_planning.sql" to 535372252,
        "V19__version_reviews.sql" to 1832065989,
        "V20__user_credential_revision.sql" to 289120118,
        "V21__semver_prerelease_order.sql" to 1326345492,
        "V22__toadie_remote_revision.sql" to 534570132,
        "V23__toadie_registry_sync.sql" to -620322693,
        "V24__toadie_declared_adoption.sql" to -1787468587,
        "V25__cap_contract_version_findings.sql" to 1044594409,
        "V26__user_sso_identity_and_protocol.sql" to -974782344,
    )

    @Test
    fun `every migration file matches its applied Flyway checksum`() {
        val dir = Path.of("src/main/resources/db/migration")
        val files = dir.listDirectoryEntries("*.sql").associate { it.name to flywayChecksum(it) }
        assertEquals(
            pinned.keys.sorted(),
            files.keys.sorted(),
            "Migration files and the pinned manifest must list the same set — add the new file's checksum here",
        )
        for ((name, expected) in pinned) {
            assertEquals(
                expected,
                files.getValue(name),
                "$name changed after being applied — revert the edit; existing databases would fail Flyway validation",
            )
        }
    }

    // Flyway's algorithm: CRC32 over each line's UTF-8 bytes (terminators excluded), BOM stripped.
    private fun flywayChecksum(file: Path): Int {
        val crc = CRC32()
        Files.readString(file).removePrefix("﻿").lineSequence().forEach { crc.update(it.toByteArray()) }
        return crc.value.toInt()
    }
}

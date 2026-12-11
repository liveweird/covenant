package ch.nokillswit

import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

object PostgresTestSupport {
    private val container: PostgreSQLContainer by lazy {
        PostgreSQLContainer(
            DockerImageName
                .parse(
                    "postgres:18.7-alpine3.24@" +
                        "sha256:ac1095d3d8f13389d89c7e136adc59e9052b550bb5be1cd5f32348e81502a35a",
                )
                .asCompatibleSubstituteFor("postgres"),
        ).apply {
            withDatabaseName("covenant_test")
            withUsername("covenant")
            withPassword("covenant")
            start()
            Runtime.getRuntime().addShutdownHook(Thread { stop() })
        }
    }

    val jdbcUrl: String get() = container.jdbcUrl
    val user: String get() = container.username
    val password: String get() = container.password
    /** The URL WITHOUT Testcontainers' driver parameters — the shape the environments registry admits. */
    val plainJdbcUrl: String
        get() = "jdbc:postgresql://${container.host}:${container.firstMappedPort}/${container.databaseName}"
    val r2dbcUrl: String
        get() = "r2dbc:postgresql://${container.host}:${container.firstMappedPort}/${container.databaseName}"
}

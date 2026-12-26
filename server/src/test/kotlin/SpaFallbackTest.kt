package ch.nokillswit

import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.io.path.writeText
import kotlin.test.*

/**
 * Production serving of the built SPA (`web.staticDir`). A direct load of a client-side route must
 * answer with the shell, including the public `/toadie/:blueprint/:identifier` URL whose identifier
 * may carry an encoded slash: Ktor's static route rejects such a segment with a 400 since 3.6.3.
 */
class SpaFallbackTest {

    private lateinit var staticDir: Path

    @BeforeTest
    fun createSpa() {
        staticDir = createTempDirectory("covenant-spa")
        staticDir.resolve("index.html").writeText(SHELL)
        Files.createDirectory(staticDir.resolve("assets")).resolve("app-abc123.js").writeText(SCRIPT)
    }

    @OptIn(ExperimentalPathApi::class)
    @AfterTest
    fun deleteSpa() = staticDir.deleteRecursively()

    private fun spaTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        configureApp("web.staticDir" to staticDir.toString())
        startApplication()
        block()
    }

    private suspend fun assertShell(response: HttpResponse, path: String) {
        assertEquals(HttpStatusCode.OK, response.status, path)
        assertEquals(ContentType.Text.Html, response.contentType()?.withoutParameters(), path)
        assertEquals(SHELL, response.bodyAsText(), path)
        assertNull(response.headers[HttpHeaders.CacheControl], "the un-hashed shell must stay uncached: $path")
        assertNotNull(response.headers["Content-Security-Policy"], path)
    }

    @Test
    fun `client-side routes answer with the SPA shell`() = spaTest {
        for (path in listOf("/", "/contracts", "/contracts/42/versions/7")) assertShell(client.get(path), path)
    }

    @Test
    fun `Toadie entity URLs answer with the SPA shell whatever the identifier encodes`() = spaTest {
        val identifiers = listOf(
            "payments-api",
            "team%2Fx",
            "team%2Fsub%2Fx",
            "%2E%2E%2Fx",
            "a%5Cb",
            "a%2Bb:c@d=e",
            "us%C5%82uga",
            "team%2Fx/",
        )
        for (blueprint in listOf("api", "dataset")) {
            for (identifier in identifiers) {
                val path = "/toadie/$blueprint/$identifier"
                assertShell(client.get(path), path)
            }
        }
        assertEquals(HttpStatusCode.OK, client.head("/toadie/api/team%2Fx").status)
    }

    @Test
    fun `built assets are still served as files`() = spaTest {
        val response = client.get("/assets/app-abc123.js")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(SCRIPT, response.bodyAsText())
        assertNotNull(response.headers[HttpHeaders.CacheControl], "hashed assets are cacheable")
    }

    private companion object {
        const val SHELL = "<!doctype html><title>Covenant</title><div id=\"root\"></div>"
        const val SCRIPT = "console.log('covenant')"
    }
}

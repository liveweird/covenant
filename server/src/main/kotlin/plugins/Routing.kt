package ch.nokillswit.plugins

import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import java.io.File

fun Application.configureRouting() {
    val staticDir = environment.config.propertyOrNull("web.staticDir")?.getString()?.takeIf { it.isNotBlank() }

    routing {
        if (staticDir != null) {
            // Serve the built React SPA: hashed assets plus a fallback to index.html
            // so React Router owns the non-/api URL space. When unset (local dev / tests),
            // the SPA is served by Vite and this module installs no routes.
            singlePageApplication {
                filesPath = staticDir
                defaultPage = "index.html"
            }
            // Toadie links to `/toadie/{blueprint}/{identifier}` with the identifier percent-encoded,
            // so it may hold a `%2F`. The static route above answers 400 to such a segment (Ktor
            // 3.6.3+), hence this explicit one. It always sends the shell and never reads the path.
            val shell = File(staticDir, "index.html")
            get("/toadie/{...}") { call.respondFile(shell) }
        }
    }
}

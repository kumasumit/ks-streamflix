package com.ks.streamflix.plugins.documents

import com.ks.streamflix.api.DocumentsApi
import com.ks.streamflix.server.http.SessionPrincipal
import com.ks.streamflix.server.plugin.SESSION_AUTH
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route

/** The plugin's API. */
internal fun Route.documentRoutes(searcher: DocumentSearcher) {
    authenticate(SESSION_AUTH) {
        route(DocumentsApi.BASE) {
            get("search") {
                val q = call.request.queryParameters
                call.respond(searcher.search(call.principal<SessionPrincipal>()!!.user, q["q"].orEmpty(), q["library"], q["limit"]?.toIntOrNull()))
            }
        }
    }
}

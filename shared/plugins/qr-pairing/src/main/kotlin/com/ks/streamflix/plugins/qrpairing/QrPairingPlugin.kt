package com.ks.streamflix.plugins.qrpairing

import com.ks.streamflix.api.Flags
import com.ks.streamflix.api.QrPairingApi
import com.ks.streamflix.api.QrProve
import com.ks.streamflix.api.Trains
import com.ks.streamflix.server.domain.localAddresses
import com.ks.streamflix.server.http.ConnectionValue
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.post

/**
 * Plugin `qr-pairing` (phase 2, train B; specs/qr-pairing.md): a dashboard page on the server
 * computer shows a QR code, and phones and desktop apps pair with it over the home network. Without
 * the train and the QR flag ([Flags.QR], off in every build) it adds nothing: no route, no page, no link.
 */
class QrPairingPlugin(
    private val enabled: Boolean = Trains.B && Flags.QR,
    private val clock: () -> Long = System::currentTimeMillis,
    private val addresses: () -> List<String> = ::localAddresses,
) : ServerPlugin {
    override val id = "qr-pairing"

    /** Set once installed with the train on. */
    var service: QrPairingService? = null
        private set

    override fun install(context: PluginContext) {
        if (!enabled) return
        val pairing = QrPairingService(context.core, clock)
        service = pairing
        val pages = QrPages(context.core, context.strings, pairing, addresses)
        val challenges = ConnectionValue<Issued>("qr-challenge")
        context.addAdminPage("qr.page.title", QrPages.HOME)
        context.routes {
            // Over TLS only: the value tying the two steps together lives on the TLS connection.
            post(QrPairingApi.CHALLENGE) {
                var kept = true
                val challenge = pairing.challenge { kept = challenges.put(call, it) }
                if (!kept) return@post call.respond(io.ktor.http.HttpStatusCode.NotFound)
                call.respond(challenge)
            }
            post(QrPairingApi.PROVE) {
                val issued = challenges.take(call)
                call.respond(pairing.prove(call.receive<QrProve>(), issued, call.request.local.remoteAddress))
            }
            pages.routes(this)
        }
    }
}

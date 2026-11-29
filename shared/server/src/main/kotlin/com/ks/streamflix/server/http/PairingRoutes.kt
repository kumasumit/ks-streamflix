package com.ks.streamflix.server.http

import com.ks.streamflix.api.DeviceList
import com.ks.streamflix.api.OpenPairing
import com.ks.streamflix.api.PairFinish
import com.ks.streamflix.api.PairStart
import com.ks.streamflix.api.PairWindow
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.SESSION_AUTH
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post

/** Pairing (devices, over TLS) and the owner's device list (this computer only). */
internal fun Route.pairingRoutes(core: Core) {
    post(PairingApi.START) { call.respond(core.pairing.start(call.receive<PairStart>(), call.request.local.remoteAddress)) }

    // The key is bound to this server's own certificate: a device that saw another one fails here.
    post(PairingApi.FINISH) { call.respond(core.pairing.finish(call.receive<PairFinish>(), core.info().serverId, call.request.local.remoteAddress)) }

    authenticate(SESSION_AUTH) {
        post(PairingApi.WINDOW) {
            call.requireAdmin()
            val w = core.pairing.open(call.receive<OpenPairing>().userId)
            call.respond(HttpStatusCode.Created, PairWindow(w.pin, w.userId, w.expires, w.failures))
        }
        get(PairingApi.WINDOW) {
            call.requireAdmin()
            val w = core.pairing.current() ?: throw DomainException("pair.error.none", DomainException.Kind.NOT_FOUND)
            call.respond(PairWindow(w.pin, w.userId, w.expires, w.failures))
        }
        delete(PairingApi.WINDOW) {
            call.requireAdmin()
            core.pairing.close()
            call.respond(HttpStatusCode.NoContent)
        }
        get(PairingApi.DEVICES) {
            call.requireAdmin()
            call.respond(DeviceList(core.auth.devices()))
        }
        delete("${PairingApi.DEVICES}/{id}") {
            call.requireAdmin()
            val id = call.parameters["id"]?.toLongOrNull() ?: throw DomainException("devices.error.notFound", DomainException.Kind.NOT_FOUND)
            core.auth.revokeDevice(id)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

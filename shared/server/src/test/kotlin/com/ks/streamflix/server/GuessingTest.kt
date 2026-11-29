package com.ks.streamflix.server

import com.ks.streamflix.api.ApiError
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Credentials
import com.ks.streamflix.api.PairFinish
import com.ks.streamflix.api.PairStart
import com.ks.streamflix.api.PairStarted
import com.ks.streamflix.pairing.Pairing
import com.ks.streamflix.server.domain.AttemptLimit
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.domain.LogRedaction
import com.ks.streamflix.server.domain.PairingService
import com.ks.streamflix.server.http.RemoteRoute
import com.ks.streamflix.server.http.literalAddress
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Phase 2, train D (specs/remote-listener.md): lockouts, redacted output and the route patterns. */
class GuessingTest {
    @Test fun lockoutsDoubleAndAllCallersShareACap() {
        var now = 1_000_000L
        val limit = AttemptLimit({ now }, attempts = 3, lockMillis = 1_000, longestMillis = 3_000, overall = 20)
        fun fail(times: Int) = repeat(times) { limit.failed("a") }
        fail(2)
        assertFalse(limit.locked("a"))
        fail(1)
        assertTrue(limit.locked("a"))
        assertFalse(limit.locked("b"))
        for (expected in listOf(1_000L, 2_000L, 3_000L, 3_000L)) {
            now += expected - 1
            assertTrue(limit.locked("a"), "locked for $expected ms")
            now += 1
            assertFalse(limit.locked("a"))
            fail(3)
        }
        limit.succeeded("a")
        assertFalse(limit.locked("a"))
        // Twenty failures of anyone within an hour lock everyone, until the hour has passed.
        now += 3_600_000
        repeat(20) { limit.failed("caller $it") }
        assertTrue(limit.locked("someone else"))
        now += 3_600_000
        assertFalse(limit.locked("someone else"))
    }

    @Test fun signInLocksOutOnlyWithTheTrain() {
        for (trainD in listOf(false, true)) {
            TestServer(trainD = trainD).use { t ->
                t.setupOwner()
                fun signIn(password: String) = t.send(ApiV1.LOGIN, "POST", ApiV1.json.encodeToString(Credentials("owner", password)))
                // Sent all at once, they are still counted one by one.
                val statuses = java.util.concurrent.CompletableFuture.supplyAsync { (1..8).toList().parallelStream().map { signIn("wrong-password").statusCode() }.toList() }.get()
                if (trainD) assertEquals(5, statuses.count { it == 401 }, "$statuses")
                val after = signIn("secret-pass")
                assertEquals(429, after.statusCode())
                assertEquals(if (trainD) "auth.error.tooManyLater" else "auth.error.tooMany", ApiV1.json.decodeFromString<ApiError>(after.body()).code)
            }
        }
    }

    @Test fun passwordChecksAreCappedWithTheTrain() = TestServer(trainD = true).use { t ->
        t.setupOwner()
        runBlocking {
            repeat(5) { assertFalse(t.server.auth.checkPassword(1, "wrong-password")) }
            assertFailsWith<DomainException> { t.server.auth.checkPassword(1, "secret-pass") }
        }
        // Sign-in is counted apart.
        assertEquals(200, t.send(ApiV1.LOGIN, "POST", ApiV1.json.encodeToString(Credentials("owner", "secret-pass"))).statusCode())
    }

    @Test fun wrongPinsLockTheCallerOutLongerThanOneWindow() = TestServer().use { t ->
        t.setupOwner()
        var now = 0L
        val pairing = PairingService(t.server.auth, t.server.identity.id, { "test" }, clock = { now }, hardened = true)
        suspend fun attempt(caller: String, pin: String) {
            val device = Pairing.Participant(Pairing.CLIENT, pin)
            val started: PairStarted = pairing.start(PairStart("Phone", device.round1), caller)
            device.receive(started.round1)
            val round2 = device.round2()
            device.receive(started.round2)
            val key = device.key(t.server.identity.id)
            pairing.finish(PairFinish(started.pairingId, round2, Pairing.confirm(key, Pairing.CLIENT, started.pairingId)), t.server.identity.id, caller)
        }
        runBlocking {
            fun wrong(pin: String) = if (pin == "0000") "0001" else "0000"
            val first = pairing.open(1)
            suspend fun fails(pin: String) = assertEquals("pair.error.wrongPin", assertFailsWith<DomainException> { attempt("10.0.0.2", wrong(pin)) }.code)
            repeat(3) { fails(first.pin) }
            val next = pairing.open(1)
            repeat(2) { fails(next.pin) }
            // A new window does not give the same caller new tries; another caller is not locked.
            val second = pairing.open(1)
            assertEquals("pair.error.tooMany", assertFailsWith<DomainException> { attempt("10.0.0.2", second.pin) }.code)
            attempt("10.0.0.3", second.pin)
            now += PairingService.LOCKOUT_MILLIS
            attempt("10.0.0.2", pairing.open(1).pin)
        }
    }

    @Test fun keysAndTokensAreTakenOutOfEveryLine() {
        val secret = "A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8S9t0U1v"
        val session = "0123456789abcdef0123456789abcdef"
        val lines = listOf(
            "GET /api/v1/items/3/stream?key=1790000000000.d4p1.$secret HTTP/1.1",
            "bad key 1790000000000.u1.$secret!",
            "Authorization: Bearer sfd1.12.$secret",
            "credential sfd1.12.$secret refused",
            "Bearer $secret",
            "http://localhost:8743/admin?t=$secret",
            "Cookie: sf_session=$secret; sf_csrf_dev=$secret; __Host-sf_admin=$secret",
            "X-StreamFlix-Profile: $secret",
            "failed: /api/v1/plugins/transcode/sessions/$session/index.m3u8",
            "link ksstreamflix-pair:v1?s=$session&k=$secret",
        )
        lines.forEach {
            val clean = LogRedaction.line(it)
            assertFalse(secret in clean || session in clean, clean)
        }
        val plain = "Scanned Films: 2 added, 0 updated, 0 removed (/Volumes/Films/Bearer of News.mkv?)"
        assertEquals(plain, LogRedaction.line(plain))

        val out = ByteArrayOutputStream()
        val before = System.out
        val beforeError = System.err
        System.setOut(PrintStream(out, true))
        System.setErr(PrintStream(out, true))
        try {
            TestServer(trainD = true).use {
                print("one ?key=$secret ")
                println("and a name: फ़िल्म")
                System.err.println(IllegalStateException("sfd1.1.$secret"))
                org.slf4j.LoggerFactory.getLogger("test").error("request /x?key={}", secret)
            }
        } finally {
            System.setOut(before)
            System.setErr(beforeError)
        }
        val written = out.toByteArray().toString(Charsets.UTF_8)
        assertFalse(secret in written, written)
        assertContains(written, "[removed] and a name:")
    }

    @Test fun routesMatchOnlyThePathAsWritten() {
        val route = RemoteRoute("GET /api/v1/items/{id}/stream")
        assertEquals(listOf("12"), route.match("GET", "/api/v1/items/12/stream"))
        for (path in listOf("/api/v1/items/12/stream/", "/api/v1//items/12/stream", "/api/v1/items/%31/stream", "/api/v1/items/../stream", "/api/v1/items/12/stream.vtt", "https://x/api/v1/items/12/stream")) {
            assertNull(route.match("GET", path), path)
        }
        assertNull(route.match("POST", "/api/v1/items/12/stream"))
        val file = RemoteRoute("GET /s/{name}/{file}")
        assertNotNull(file.match("GET", "/s/ab/seg_00001.m4s"))
        for (path in listOf("/s/ab/..", "/s/ab/.", "/s/ab/a.b.c", "/s/../x")) assertNull(file.match("GET", path), path)
        assertNotNull(literalAddress("192.168.1.2"))
        assertNotNull(literalAddress("[::1]"))
        for (text in listOf("proxy.example", "300.1.1.1", "1.2.3", "", "localhost", "a:b.example")) assertNull(literalAddress(text), text)
    }
}

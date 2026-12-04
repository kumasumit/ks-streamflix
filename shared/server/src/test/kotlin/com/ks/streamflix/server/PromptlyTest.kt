package com.ks.streamflix.server

import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.domain.promptly
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking

class PromptlyTest {
    @Test fun aFileThatOpensIsReturnedAndItsOwnFailurePassedOn() = runBlocking {
        assertEquals(7, promptly { 7 })
        assertEquals("item.error.missing", assertFailsWith<DomainException> { promptly { throw DomainException("item.error.missing", DomainException.Kind.NOT_FOUND) } }.code)
        Unit
    }

    // issue: SF-009
    @Test fun aFileHeldBackIsReportedInsteadOfWaitedFor() = runBlocking {
        val answered = CountDownLatch(1)
        val error = assertFailsWith<DomainException> { promptly(waitMs = 100) { answered.await() } }
        assertEquals("item.error.folderWaiting", error.code)
        answered.countDown()
    }
}

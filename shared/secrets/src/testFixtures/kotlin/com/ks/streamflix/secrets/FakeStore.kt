package com.ks.streamflix.secrets

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A secure store in memory, so no test touches the computer's own. */
class FakeStore : SecureStore {
    val entries = ConcurrentHashMap<String, ByteArray>()
    private val next = AtomicInteger()

    /** Refuses everything, as a locked store. */
    @Volatile var locked = false
    /** Gives back something else than was put in. */
    @Volatile var garbles = false

    override fun protect(value: ByteArray): String {
        check()
        val reference = "item-${next.incrementAndGet()}"
        entries[reference] = value.copyOf()
        return reference
    }

    override fun reveal(reference: String): ByteArray {
        check()
        val value = entries[reference] ?: throw SecureStoreException("No such item")
        return if (garbles) value + 0 else value.copyOf()
    }

    override fun forget(reference: String) {
        check()
        entries.remove(reference)
    }

    private fun check() {
        if (locked) throw SecureStoreException("Locked")
    }
}

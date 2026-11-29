package com.ks.streamflix.server.domain

import com.ks.streamflix.api.User

/**
 * Who a paired device watches as, when a plugin lets it choose (phase 2, train B: viewing profiles).
 * Without one, a device watches as the user it was paired for.
 */
interface DeviceViewers {
    /** The user [deviceId] watches as, given the request's profile [session]; null: none chosen, or it ended. */
    suspend fun viewer(deviceId: Long, session: String?): User?

    /** The user [userId] while [deviceId] still watches as them, for stream links and conversions; else null. */
    suspend fun stillWatching(deviceId: Long, userId: Long): User?

    /** Whether the administrator allows [deviceId] to connect from outside the home network. */
    suspend fun remoteAllowed(deviceId: Long): Boolean = false
}

package com.ks.streamflix.client

import kotlinx.coroutines.flow.StateFlow

/**
 * An activity that says whether it is the one in use, with its window in front: the app switcher
 * (and the notification shade) can take that away without pausing it.
 */
interface InUse {
    val inUse: StateFlow<Boolean>
}

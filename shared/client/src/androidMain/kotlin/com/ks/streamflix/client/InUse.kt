package com.ks.streamflix.client

import kotlinx.coroutines.flow.StateFlow

/** An activity that says whether it is the one in use: the app switcher can take that away without pausing it. */
interface InUse {
    val inUse: StateFlow<Boolean>
}

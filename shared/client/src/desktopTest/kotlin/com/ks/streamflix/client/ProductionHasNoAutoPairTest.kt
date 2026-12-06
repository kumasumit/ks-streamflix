package com.ks.streamflix.client

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/**
 * Owner rule, 2026-12-06: no pairing path without a person exists in a production app. In a production compile the classes of
 * the DEV-only source set (src/devPairMain) are not there at all; in a DEV compile (-PksVariant=dev) they are, and DevAutoPairTest runs.
 */
class ProductionHasNoAutoPairTest {
    private val dev = System.getProperty("streamflix.test.devBuild") == "true"
    private val classes = listOf("com.ks.streamflix.client.DevPairFile", "com.ks.streamflix.client.DevAutoPairKt")

    // issue: SF-034
    @Test fun aProductionBuildContainsNoAutoPairingClass() {
        for (name in classes) {
            if (dev) assertNotNull(Class.forName(name)) else assertFailsWith<ClassNotFoundException>("$name must not exist in production") { Class.forName(name) }
        }
    }
}

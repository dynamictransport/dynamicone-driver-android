package com.dynamictransport.dynamicone.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CellularFallbackRuleTest {

    @Test
    fun `mobile data is asked for only beside a Wi-Fi without internet`() {
        // A camera's own network that the user chose to keep.
        assertTrue(CellularFallbackRule.needed(DefaultNetworkState(wifi = true, validated = false)))

        assertFalse(CellularFallbackRule.needed(DefaultNetworkState(wifi = true, validated = true)))
        // Mobile data is the default already, with or without internet behind it.
        assertFalse(CellularFallbackRule.needed(DefaultNetworkState(wifi = false, validated = true)))
        assertFalse(CellularFallbackRule.needed(DefaultNetworkState(wifi = false, validated = false)))
        // No network at all: Android brings mobile data up by itself.
        assertFalse(CellularFallbackRule.needed(null))
    }
}

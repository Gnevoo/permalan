// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DevFlagsTest {

    private val prop = "permalan.test.flag"

    private fun withProperty(value: String?, block: () -> Unit) {
        val previous = System.getProperty(prop)
        if (value == null) System.clearProperty(prop) else System.setProperty(prop, value)
        try {
            block()
        } finally {
            if (previous == null) System.clearProperty(prop) else System.setProperty(prop, previous)
        }
    }

    private fun withUploadInterval(value: String?, block: () -> Unit) {
        val key = DevFlags.UPLOAD_INTERVAL_SECONDS
        val previous = System.getProperty(key)
        if (value == null) System.clearProperty(key) else System.setProperty(key, value)
        try {
            block()
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
        }
    }

    @Test
    fun `typeList is null when the property is unset`() {
        withProperty(null) {
            assertNull(dev.hopline.DevFlags.typeList(prop))
        }
    }

    @Test
    fun `typeList trims and drops empty entries`() {
        withProperty(" upnp , p2p ,,") {
            assertEquals(setOf("upnp", "p2p"), dev.hopline.DevFlags.typeList(prop))
        }
    }

    @Test
    fun `typeList is null when the property is empty`() {
        withProperty("") {
            assertNull(dev.hopline.DevFlags.typeList(prop))
        }
    }

    @Test
    fun `uploadIntervalMillis is null when unset`() {
        withUploadInterval(null) {
            assertNull(DevFlags.uploadIntervalMillis())
        }
    }

    @Test
    fun `uploadIntervalMillis converts seconds to millis`() {
        withUploadInterval("60") {
            assertEquals(60000L, DevFlags.uploadIntervalMillis())
        }
    }

    @Test
    fun `uploadIntervalMillis enforces the 30 second minimum`() {
        withUploadInterval("5") {
            assertEquals(30000L, DevFlags.uploadIntervalMillis())
        }
    }

    @Test
    fun `uploadIntervalMillis is null for non-numeric values`() {
        withUploadInterval("abc") {
            assertNull(DevFlags.uploadIntervalMillis())
        }
    }
}

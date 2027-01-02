package com.minetallest.openmi

import com.minetallest.openmi.data.AppSettings
import com.minetallest.openmi.data.WhatsNewCatalog
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsNewCatalogTest {

    @Test
    fun `shouldShowWhatsNew returns true on fresh install and upgrades, false when already seen`() {
        // Fresh install (blank lastSeenVersion) should show popup
        assertTrue(WhatsNewCatalog.shouldShowWhatsNew(currentVersion = "2.0.3", lastSeenVersion = ""))
        assertTrue(WhatsNewCatalog.shouldShowWhatsNew(currentVersion = "v2.0.3", lastSeenVersion = "  "))

        // Upgrade from older version should show popup
        assertTrue(WhatsNewCatalog.shouldShowWhatsNew(currentVersion = "2.0.3", lastSeenVersion = "2.0.2"))
        assertTrue(WhatsNewCatalog.shouldShowWhatsNew(currentVersion = "2.0.4", lastSeenVersion = "2.0.3"))

        // Same version (with or without 'v' prefix) should not re-show popup
        assertFalse(WhatsNewCatalog.shouldShowWhatsNew(currentVersion = "2.0.3", lastSeenVersion = "2.0.3"))
        assertFalse(WhatsNewCatalog.shouldShowWhatsNew(currentVersion = "v2.0.3", lastSeenVersion = "2.0.3"))
        assertFalse(WhatsNewCatalog.shouldShowWhatsNew(currentVersion = "2.0.3", lastSeenVersion = "V2.0.3"))

        // Blank current version should never show
        assertFalse(WhatsNewCatalog.shouldShowWhatsNew(currentVersion = "", lastSeenVersion = ""))
    }

    @Test
    fun `releaseForVersion matches bundled releases and falls back cleanly for newer versions`() {
        val v211 = WhatsNewCatalog.releaseForVersion("v2.1.1-test")
        assertEquals("2.1.1-test", v211.version)
        assertTrue(v211.items.isNotEmpty())

        val v204 = WhatsNewCatalog.releaseForVersion("v2.0.4")
        assertEquals("2.0.4", v204.version)
        assertTrue(v204.items.isNotEmpty())

        val v200 = WhatsNewCatalog.releaseForVersion("2.0.0")
        assertEquals("2.0.0", v200.version)
        assertTrue(v200.items.isNotEmpty())

        val future = WhatsNewCatalog.releaseForVersion("2.1.0")
        assertEquals("2.1.0", future.version)
        assertTrue(future.items.isNotEmpty())
    }

    @Test
    fun `earlierReleases excludes the active release`() {
        val earlier = WhatsNewCatalog.earlierReleases("2.1.1-test")
        assertTrue(earlier.isNotEmpty())
        assertTrue(earlier.none { WhatsNewCatalog.normalizeVersion(it.version) == "2.1.1-test" })
        assertTrue(earlier.any { WhatsNewCatalog.normalizeVersion(it.version) == "2.0.4" })
    }

    @Test
    fun `AppSettings deserializes legacy json without lastSeenWhatsNewVersion as blank`() {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        }
        val parsed = json.decodeFromString(AppSettings.serializer(), """{"theme":"dark"}""")
        assertEquals("", parsed.lastSeenWhatsNewVersion)
        assertTrue(WhatsNewCatalog.shouldShowWhatsNew("2.0.3", parsed.lastSeenWhatsNewVersion))
    }
}

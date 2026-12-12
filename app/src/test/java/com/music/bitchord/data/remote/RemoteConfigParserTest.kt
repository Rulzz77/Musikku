package com.music.bitchord.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteConfigParserTest {

    @Test
    fun validConfigReadsRevisionAndFeatureFlags() {
        val parsed = parseRemoteConfig(
            """
            {
              "schemaVersion": 1,
              "revision": 4,
              "features": {
                "globalSearch": false,
                "playlistSearch": true
              }
            }
            """.trimIndent(),
        )

        assertNotNull(parsed)
        assertEquals(4, parsed?.revision)
        assertFalse(parsed!!.features.globalSearch)
        assertTrue(parsed.features.playlistSearch)
    }

    @Test
    fun missingFeatureFlagsKeepFeaturesEnabled() {
        val parsed = parseRemoteConfig(
            """
            {
              "schemaVersion": 1,
              "revision": 1,
              "features": {}
            }
            """.trimIndent(),
        )

        assertNotNull(parsed)
        assertTrue(parsed!!.features.globalSearch)
        assertTrue(parsed.features.playlistSearch)
    }

    @Test
    fun mandatoryUpdatePolicyIsParsedAndComparedNumerically() {
        val parsed = parseRemoteConfig(
            """
            {
              "schemaVersion": 1,
              "revision": 5,
              "features": {},
              "update": {
                "mode": "mandatory",
                "minimumSupportedVersion": "1.1.0",
                "message": "Update wajib"
              }
            }
            """.trimIndent(),
        )

        assertNotNull(parsed)
        assertEquals(RemoteUpdateMode.MANDATORY, parsed?.update?.mode)
        assertEquals("1.1.0", parsed?.update?.minimumSupportedVersion)
        assertEquals("Update wajib", parsed?.update?.message)
        assertTrue(isBelowMinimumVersion("1.0.9", "1.1.0"))
        assertFalse(isBelowMinimumVersion("1.1.0", "1.1.0"))
        assertFalse(isBelowMinimumVersion("1.2.0", "1.1.0"))
    }

    @Test
    fun invalidMinimumVersionFallsBackToNonBlockingDefault() {
        val parsed = parseRemoteConfig(
            """
            {
              "schemaVersion": 1,
              "revision": 6,
              "features": {},
              "update": {
                "mode": "mandatory",
                "minimumSupportedVersion": "1.10.0"
              }
            }
            """.trimIndent(),
        )

        assertNotNull(parsed)
        assertEquals("0.0.0", parsed?.update?.minimumSupportedVersion)
        assertFalse(isBelowMinimumVersion("1.0.0", "1.10.0"))
        assertFalse(isCompactAppVersion("1.10.0"))
    }

    @Test
    fun unknownSchemaVersionIsRejected() {
        val parsed = parseRemoteConfig(
            """
            {
              "schemaVersion": 2,
              "revision": 2,
              "features": {}
            }
            """.trimIndent(),
        )

        assertNull(parsed)
    }

    @Test
    fun malformedOrIncompleteJsonIsRejected() {
        assertNull(parseRemoteConfig("{"))
        assertNull(parseRemoteConfig("""{"schemaVersion":1,"revision":1}"""))
        assertNull(parseRemoteConfig("""{"schemaVersion":1,"revision":0,"features":{}}"""))
    }

    @Test
    fun invalidFlagValueFallsBackToEnabled() {
        val parsed = parseRemoteConfig(
            """
            {
              "schemaVersion": 1,
              "revision": 3,
              "features": {
                "globalSearch": "disabled",
                "playlistSearch": false
              }
            }
            """.trimIndent(),
        )

        assertNotNull(parsed)
        assertTrue(parsed!!.features.globalSearch)
        assertFalse(parsed.features.playlistSearch)
    }
}

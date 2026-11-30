package dev.eigger.hassble.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRedactorTest {
    @Test
    fun authMessageAccessTokenIsRedacted() {
        val out = LogRedactor.redact("""{"type":"auth","access_token":"abc.DEF-123"}""")
        assertEquals("""{"type":"auth","access_token":"***"}""", out)
    }

    @Test
    fun refreshTokenIsRedacted() {
        val out = LogRedactor.redact("""{"access_token":"a1","refresh_token":"r2","expires_in":1800}""")
        assertEquals("""{"access_token":"***","refresh_token":"***","expires_in":1800}""", out)
    }

    @Test
    fun escapedQuoteInsideValueDoesNotLeakTail() {
        val out = LogRedactor.redact("""{"password":"ab\"cd"}""")
        assertEquals("""{"password":"***"}""", out)
    }

    @Test
    fun tuyaLocalKeyIsRedactedFromJsonAndYaml() {
        val secret = "TuyaLocalKey1234"
        val json = LogRedactor.redact("""{"local_key":"$secret"}""")
        assertEquals("""{"local_key":"***"}""", json)
        assertFalse(json.contains(secret))

        val yaml = LogRedactor.redact("local_key: \"$secret\"\n")
        assertEquals("local_key: \"***\"\n", yaml)
        assertFalse(yaml.contains(secret))
    }

    @Test
    fun tuyaCloudCredentialsAndUuidAreRedactedFromJsonAndYaml() {
        val json = LogRedactor.redact("""{"access_id":"cloud-id","access_secret":"cloud-secret","uuid":"device-uuid"}""")
        assertEquals("""{"access_id":"***","access_secret":"***","uuid":"***"}""", json)
        assertFalse(json.contains("cloud-id"))
        assertFalse(json.contains("cloud-secret"))
        assertFalse(json.contains("device-uuid"))

        val yaml = LogRedactor.redact("access_secret: \"cloud-secret\"\nuuid: 'device-uuid'\n")
        assertFalse(yaml.contains("cloud-secret"))
        assertFalse(yaml.contains("device-uuid"))
        assertTrue(yaml.contains("***"))
    }

    @Test
    fun normalMessagesAreUnchanged() {
        val msg = """{"id":5,"type":"ws_bridge/state","entity_id":"sensor.x","state":"12.5"}"""
        assertEquals(msg, LogRedactor.redact(msg))
    }

    @Test
    fun tokenValueIsAbsentFromOutput() {
        val secret = "SuperSecretToken123"
        val out = LogRedactor.redact("""{"type":"auth","access_token":"$secret"}""")
        assertFalse(out.contains(secret))
        assertTrue(out.contains("***"))
    }
}

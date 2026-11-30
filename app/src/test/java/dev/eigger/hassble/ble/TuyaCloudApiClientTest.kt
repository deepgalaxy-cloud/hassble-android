package dev.eigger.hassble.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TuyaCloudApiClientTest {
    @Test
    fun `normalizes supported Tuya regional HTTPS endpoints`() {
        assertEquals(
            "https://openapi.tuyaus.com",
            TuyaCloudApiClient.normalizeBaseUrl("https://openapi.tuyaus.com/"),
        )
        assertEquals(
            "https://openapi-weaz.tuyaeu.com",
            TuyaCloudApiClient.normalizeBaseUrl("https://openapi-weaz.tuyaeu.com"),
        )
        assertEquals(
            "https://openapi-sg.iotbing.com",
            TuyaCloudApiClient.normalizeBaseUrl("https://openapi-sg.iotbing.com"),
        )
    }

    @Test
    fun `rejects non HTTPS and untrusted Tuya lookalike hosts`() {
        assertThrows(IllegalArgumentException::class.java) {
            TuyaCloudApiClient.normalizeBaseUrl("http://openapi.tuyaus.com")
        }
        assertThrows(IllegalArgumentException::class.java) {
            TuyaCloudApiClient.normalizeBaseUrl("https://openapi.tuyaus.com.attacker.example")
        }
        assertThrows(IllegalArgumentException::class.java) {
            TuyaCloudApiClient.normalizeBaseUrl("https://user:secret@openapi.tuyaus.com")
        }
    }

    @Test
    fun `cloud signatures are deterministic uppercase HMAC SHA256 and bind the access token`() {
        val tokenRequest = TuyaCloudRequestSigner.sign(
            clientId = "client-id",
            clientSecret = "client-secret",
            accessToken = null,
            timestamp = "1796001342599",
            nonce = "00112233445566778899aabbccddeeff",
            method = "GET",
            pathAndQuery = "/v1.0/token?grant_type=1",
        )
        val businessRequest = TuyaCloudRequestSigner.sign(
            clientId = "client-id",
            clientSecret = "client-secret",
            accessToken = "access-token",
            timestamp = "1796001342599",
            nonce = "00112233445566778899aabbccddeeff",
            method = "GET",
            pathAndQuery = "/v1.0/devices/device-id",
        )
        assertEquals(64, tokenRequest.length)
        assertTrue(tokenRequest.all { it in '0'..'9' || it in 'A'..'F' })
        assertNotEquals(tokenRequest, businessRequest)
        assertEquals(
            tokenRequest,
            TuyaCloudRequestSigner.sign(
                clientId = "client-id",
                clientSecret = "client-secret",
                accessToken = null,
                timestamp = "1796001342599",
                nonce = "00112233445566778899aabbccddeeff",
                method = "GET",
                pathAndQuery = "/v1.0/token?grant_type=1",
            ),
        )
    }
}

package dev.eigger.hassble.ble

import dev.eigger.hassble.config.TuyaCloudSettings
import dev.eigger.hassble.config.TuyaCredentialOverride
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Minimal Tuya Cloud client used only to recover a rotated BLE local_key / UUID.
 *
 * Access ID and Secret are supplied by the owner, stored encrypted with Android Keystore,
 * and never written to logs, YAML, or the app package. The client only performs:
 *   GET /v1.0/token?grant_type=1
 *   GET /v1.0/devices/{device_id}
 */
class TuyaCloudApiClient(
    private val http: OkHttpClient = DEFAULT_HTTP,
) {
    suspend fun getDeviceCredentials(
        settings: TuyaCloudSettings,
        deviceId: String,
    ): TuyaCredentialOverride = withContext(Dispatchers.IO) {
        require(settings.isConfigured) { "Tuya Cloud credentials are not configured" }
        require(deviceId.isNotBlank() && deviceId.length <= 128) { "Tuya cloud_device_id is missing or invalid" }

        val baseUrl = normalizeBaseUrl(settings.baseUrl)
        val accessToken = getAccessToken(baseUrl, settings.accessId.trim(), settings.accessSecret.trim())
        val path = "/v1.0/devices/" + encodePathSegment(deviceId)
        val response = signedGet(
            baseUrl = baseUrl,
            pathAndQuery = path,
            clientId = settings.accessId.trim(),
            clientSecret = settings.accessSecret.trim(),
            accessToken = accessToken,
        )
        val result = response.optJSONObject("result")
            ?: throw IllegalStateException("Tuya Cloud device response did not contain a result")
        val localKey = result.optString("local_key", "")
        require(localKey.length == 16 && localKey.all { it.code in 0x20..0x7E }) {
            "Tuya Cloud returned an invalid BLE local key"
        }
        val uuid = result.optString("uuid", "").takeIf { it.isNotBlank() }
        if (uuid != null) {
            require(uuid.length == 16 && uuid.all { it.code in 0x20..0x7E }) {
                "Tuya Cloud returned an invalid BLE UUID"
            }
        }
        TuyaCredentialOverride(localKey = localKey, uuid = uuid)
    }

    private fun getAccessToken(baseUrl: String, clientId: String, clientSecret: String): String {
        val response = signedGet(
            baseUrl = baseUrl,
            pathAndQuery = "/v1.0/token?grant_type=1",
            clientId = clientId,
            clientSecret = clientSecret,
            accessToken = null,
        )
        val result = response.optJSONObject("result")
            ?: throw IllegalStateException("Tuya Cloud token response did not contain a result")
        return result.optString("access_token", "").takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Tuya Cloud did not issue an access token")
    }

    private fun signedGet(
        baseUrl: String,
        pathAndQuery: String,
        clientId: String,
        clientSecret: String,
        accessToken: String?,
    ): JSONObject {
        val timestamp = System.currentTimeMillis().toString()
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val sign = TuyaCloudRequestSigner.sign(
            clientId = clientId,
            clientSecret = clientSecret,
            accessToken = accessToken,
            timestamp = timestamp,
            nonce = nonce,
            method = "GET",
            pathAndQuery = pathAndQuery,
        )
        val request = Request.Builder()
            .url(baseUrl + pathAndQuery)
            .get()
            .header("client_id", clientId)
            .header("t", timestamp)
            .header("nonce", nonce)
            .header("sign_method", "HMAC-SHA256")
            .header("sign", sign)
            .apply { if (accessToken != null) header("access_token", accessToken) }
            .build()

        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Tuya Cloud request failed (HTTP ${response.code})")
            }
            val body = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(body) }
                .getOrElse { throw IllegalStateException("Tuya Cloud returned an invalid response") }
            if (!json.optBoolean("success", false)) {
                val code = json.opt("code")?.toString()?.take(24) ?: "unknown"
                throw IllegalStateException("Tuya Cloud rejected the request (code $code)")
            }
            return json
        }
    }

    companion object {
        private val DEFAULT_HTTP = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()

        /**
         * Accept only HTTPS hosts in Tuya's official regional API domains.
         * This prevents a mistyped/hostile endpoint from receiving the Access ID or Secret.
         */
        internal fun normalizeBaseUrl(value: String): String {
            val uri = try {
                URI(value.trim())
            } catch (_: Exception) {
                throw IllegalArgumentException("Tuya API endpoint must be a valid HTTPS URL")
            }
            require(uri.scheme.equals("https", ignoreCase = true)) {
                "Tuya API endpoint must use HTTPS"
            }
            require(uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
                (uri.port == -1 || uri.port == 443) &&
                (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/")) {
                "Tuya API endpoint must contain only the HTTPS host"
            }
            val host = uri.host?.lowercase(Locale.US)
                ?: throw IllegalArgumentException("Tuya API endpoint has no hostname")
            val trustedHosts = setOf(
                "openapi.tuyacn.com",
                "openapi.tuyaus.com",
                "openapi-ueaz.tuyaus.com",
                "openapi.tuyaeu.com",
                "openapi-weaz.tuyaeu.com",
                "openapi.tuyain.com",
                "openapi-sg.iotbing.com",
            )
            require(host in trustedHosts) {
                "Tuya API endpoint must use an official Tuya regional API host"
            }
            return "https://$host"
        }

        private fun encodePathSegment(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    }
}

/** Tuya's current Cloud Authorization HMAC-SHA256 signing rules. */
internal object TuyaCloudRequestSigner {
    private const val EMPTY_BODY_SHA256 =
        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    fun sign(
        clientId: String,
        clientSecret: String,
        accessToken: String?,
        timestamp: String,
        nonce: String,
        method: String,
        pathAndQuery: String,
    ): String {
        val stringToSign = buildString {
            append(method.uppercase(Locale.US))
            append('\n')
            append(EMPTY_BODY_SHA256)
            append('\n')
            append('\n')
            append(pathAndQuery)
        }
        val message = buildString {
            append(clientId)
            if (accessToken != null) append(accessToken)
            append(timestamp)
            append(nonce)
            append(stringToSign)
        }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(clientSecret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(message.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02X".format(it.toInt() and 0xFF) }
    }
}

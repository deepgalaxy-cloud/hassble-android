package dev.eigger.hassble.config

import com.charleskorn.kaml.Yaml
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URI

/**
 * git / raw URL에서 설정을 가져와 파싱하고 preset을 펼친다.
 * URL에 포함된 파일 경로(config.yaml 등)를 그대로 사용한다.
 *  - remote request/parse failures are returned to the caller; cache fallback is an explicit caller decision
 */
class ConfigLoader(
    private val cacheDir: File,
    private val presets: ObdPresetStore,
    private val http: OkHttpClient = sharedHttpClient,
) {
    init {
        cacheDir.mkdirs()
    }

    suspend fun load(url: String, token: String? = null): Result<GatewayConfig> =
        withContext(Dispatchers.IO) {
            val normalizedUrl = normalizeUrl(url)
            try {
                require(normalizedUrl.isNotBlank()) { "GitHub configuration URL is empty" }
                val cacheFile = cacheFileFor(normalizedUrl)
                val req = Request.Builder().url(normalizedUrl).apply {
                    if (token != null && isTrustedGitHubRawUrl(normalizedUrl)) {
                        header("Authorization", "Bearer $token")
                    }
                }.build()
                val config = http.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { "HTTP ${resp.code}" }
                    val text = resp.body!!.string()
                    val parsed = parseYaml(text)
                    writeCache(cacheFile, text)
                    parsed
                }
                Result.success(config)
            } catch (e: CancellationException) {
                // A superseded reload must stop here; never turn coroutine cancellation into a
                // fetch failure that could allow its stale config/cache to overwrite a newer load.
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    fun loadCache(url: String): GatewayConfig? {
        val cacheFile = cacheFileFor(normalizeUrl(url))
        return cacheFile.takeIf { it.exists() }?.let { parseYaml(readCacheText(it)) }
    }

    fun cacheSavedAt(url: String): Long? {
        val meta = cacheMetaFile(cacheFileFor(normalizeUrl(url)))
        return meta.takeIf { it.exists() }?.readText()?.toLongOrNull()
    }

    private fun readCacheText(cacheFile: File): String {
        val stored = cacheFile.readText()
        if (CredentialCipher.isEncrypted(stored)) {
            return CredentialCipher.decrypt(stored, CACHE_ASSOCIATED_DATA)
        }
        // Migrate cache files created by earlier app versions, which contained plaintext YAML.
        writeCache(cacheFile, stored)
        return stored
    }

    private fun writeCache(cacheFile: File, text: String) {
        cacheFile.writeText(CredentialCipher.encrypt(text, CACHE_ASSOCIATED_DATA))
        cacheMetaFile(cacheFile).writeText(System.currentTimeMillis().toString())
    }

    private fun cacheMetaFile(cacheFile: File): File =
        File(cacheFile.parent, "${cacheFile.name}.meta")

    fun parseYaml(text: String): GatewayConfig {
        require(text.isNotBlank()) { "Configuration YAML is empty" }
        return presets.expand(Yaml.default.decodeFromString(GatewayConfig.serializer(), text))
    }

    /** Remove downloaded plaintext config cache after switching to encrypted local mode. */
    fun clearCache() {
        val leftovers = cacheDir.listFiles().orEmpty().filter { file ->
            !file.delete() && file.exists()
        }
        check(leftovers.isEmpty()) {
            "Could not remove plaintext configuration cache: ${leftovers.joinToString { it.name }}"
        }
    }

    internal fun cacheFileFor(normalizedUrl: String): File {
        val hash = normalizedUrl.hashCode().toUInt().toString(16)
        val leaf = normalizedUrl.substringAfterLast('/')
            .takeIf { it.contains('.') } ?: "config.yaml"
        val safe = leaf.replace(Regex("""[^\w.\-]"""), "_")
        return File(cacheDir, "config_${hash}_$safe")
    }

    /**
     * GitHub / raw URL을 raw.githubusercontent.com 주소로 정규화한다.
     * - raw URL: 그대로 사용
     * - repo만: main/config.yaml
     * - blob/tree/직접 경로: URL에 있는 파일 경로 사용
     */
    fun normalizeUrl(url: String): String {
        val trimmed = url.trim().removeSuffix("/")
        if (trimmed.isEmpty()) return trimmed

        if (isTrustedGitHubRawUrl(trimmed)) {
            return trimmed
        }

        val githubPrefix = "https://github.com/"
        val githubHttpPrefix = "http://github.com/"
        val prefix = when {
            trimmed.startsWith(githubPrefix, ignoreCase = true) -> githubPrefix
            trimmed.startsWith(githubHttpPrefix, ignoreCase = true) -> githubHttpPrefix
            else -> return trimmed
        }

        val parts = trimmed.substring(prefix.length).split("/").filter { it.isNotEmpty() }
        if (parts.size < 2) return trimmed

        val user = parts[0]
        val repo = parts[1]

        return when {
            parts.size == 2 -> {
                "https://raw.githubusercontent.com/$user/$repo/main/config.yaml"
            }
            parts[2].equals("blob", ignoreCase = true) && parts.size >= 5 -> {
                val branch = parts[3]
                val path = parts.drop(4).joinToString("/")
                "https://raw.githubusercontent.com/$user/$repo/$branch/$path"
            }
            parts[2].equals("tree", ignoreCase = true) && parts.size >= 4 -> {
                val branch = parts[3]
                val path = parts.drop(4).joinToString("/").ifBlank { "config.yaml" }
                "https://raw.githubusercontent.com/$user/$repo/$branch/$path"
            }
            parts.size >= 3 && isYamlFile(parts.last()) -> {
                val path = parts.drop(2).joinToString("/")
                "https://raw.githubusercontent.com/$user/$repo/$path"
            }
            else -> trimmed
        }
    }

    private fun isTrustedGitHubRawUrl(url: String): Boolean {
    return try {
        val uri = URI(url)
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals(
                "raw.githubusercontent.com",
                ignoreCase = true
            ) &&
            uri.userInfo == null &&
            (uri.port == -1 || uri.port == 443)
    } catch (e: Exception) {
        false
    }
}
    
    private fun isYamlFile(name: String) =
        name.endsWith(".yaml", ignoreCase = true) || name.endsWith(".yml", ignoreCase = true)

    companion object {
        private const val CACHE_ASSOCIATED_DATA = "hassble:config-cache:v1"

        fun isHttpsUrl(url: String): Boolean = url.trim().startsWith("https://", ignoreCase = true)

        val sharedHttpClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
}

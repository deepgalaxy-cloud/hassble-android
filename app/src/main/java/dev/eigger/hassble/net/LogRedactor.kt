package dev.eigger.hassble.net

/** Redacts credentials from JSON/YAML text before logs are shared or exported. */
object LogRedactor {
    private val SENSITIVE = Regex(
        """("(?:access_token|refresh_token|token|password|client_id|client_secret|access_id|access_secret|api_key|authorization|local_key|localKey|uuid)"\s*:\s*)"(?:[^"\\]|\\.)*"""",
        RegexOption.IGNORE_CASE,
    )
    private val YAML_SENSITIVE = Regex(
        """(?im)^(\s*(?:local_key|uuid|client_id|client_secret|access_id|access_secret)\s*:\s*)("[^"]*"|\x27[^\x27]*\x27|[^\s#]+)"""
    )

    fun redact(text: String): String {
        val jsonRedacted = SENSITIVE.replace(text) { it.groupValues[1] + "\"" + "***" + "\"" }
        return YAML_SENSITIVE.replace(jsonRedacted) { it.groupValues[1] + "\"" + "***" + "\"" }
    }
}
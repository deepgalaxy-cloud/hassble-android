package dev.eigger.hassble.net

/** 라이브 로그(공유/내보내기됨)에 자격 증명이 남지 않도록 JSON/YAML 텍스트의 민감한 값을 가린다. */
object LogRedactor {
    private val SENSITIVE = Regex(
        """("(?:access_token|refresh_token|token|password|client_secret|api_key|authorization|local_key|localKey)"\s*:\s*)"(?:[^"\\]|\\.)*"""",
        RegexOption.IGNORE_CASE,
    )
    private val YAML_LOCAL_KEY = Regex("""(?im)^(\s*local_key\s*:\s*)("[^"]*"|'[^']*'|[^\s#]+)""")

    fun redact(text: String): String {
        val jsonRedacted = SENSITIVE.replace(text) { "\${it.groupValues[1]}" + "\"***\"" }
        return YAML_LOCAL_KEY.replace(jsonRedacted) { "\${it.groupValues[1]}" + "\"***\"" }
    }
}

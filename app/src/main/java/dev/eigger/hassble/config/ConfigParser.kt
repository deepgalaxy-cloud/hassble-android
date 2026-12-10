package dev.eigger.hassble.config

import com.charleskorn.kaml.Yaml

/**
 * Parses an imported local config.yaml and expands bundled OBD presets.
 * Deliberately has no URL, HTTP, cache, or remote-source implementation.
 */
class ConfigParser(private val presets: ObdPresetStore) {
    fun parseYaml(text: String): GatewayConfig {
        require(text.isNotBlank()) { "Configuration YAML is empty" }
        return presets.expand(Yaml.default.decodeFromString(GatewayConfig.serializer(), text))
    }
}

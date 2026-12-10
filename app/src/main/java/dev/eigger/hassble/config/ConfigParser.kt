package dev.eigger.hassble.config

import com.charleskorn.kaml.Yaml

/**
 * Parses the locally imported config.yaml and expands bundled OBD presets.
 * This parser deliberately has no URL, HTTP, or cache support.
 */
class ConfigParser(private val presets: ObdPresetStore) {
    fun parseYaml(text: String): GatewayConfig {
        require(text.isNotBlank()) { "Configuration YAML is empty" }
        return presets.expand(Yaml.default.decodeFromString(GatewayConfig.serializer(), text))
    }
}

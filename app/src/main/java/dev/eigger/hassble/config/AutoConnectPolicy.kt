package dev.eigger.hassble.config

/**
 * Resolves YAML auto_connect defaults separately from explicit per-device user choices.
 *
 * Missing user overrides mean "follow YAML". An explicit switch choice takes precedence.
 */
internal object AutoConnectPolicy {
    fun configDisabledIds(devices: List<DeviceConfig>): Set<String> =
        devices.mapNotNull { device ->
            val usesConnectionSource =
                device.source == Source.gatt_notify || device.source == Source.obd
            val enabledByDefault = when (device.source) {
                Source.gatt_notify -> device.gatt?.autoConnect != false
                Source.obd -> device.obd?.autoConnect != false
                else -> true
            }
            device.id.takeIf { usesConnectionSource && !enabledByDefault }
        }.toSet()

    /** User override values are the explicit switch state: true=enabled, false=disabled. */
    fun effectiveDisabledIds(
        configDisabledIds: Set<String>,
        userOverrides: Map<String, Boolean>,
    ): Set<String> {
        val result = configDisabledIds.toMutableSet()
        userOverrides.forEach { (deviceId, enabled) ->
            if (enabled) result.remove(deviceId) else result.add(deviceId)
        }
        return result
    }

    /**
     * The legacy list mixed YAML auto_connect:false defaults and user switch choices.
     * Their intent cannot be distinguished, so migrate every legacy disabled ID as an
     * explicit user OFF choice; this preserves the old effective state.
     */
    fun migrateLegacyDisabledIds(legacyDisabledIds: Set<String>): Map<String, Boolean> =
        legacyDisabledIds.associateWith { false }

    fun pruneOverrides(
        activeDeviceIds: Set<String>,
        userOverrides: Map<String, Boolean>,
    ): Map<String, Boolean> = userOverrides.filterKeys { it in activeDeviceIds }

    fun shouldRelaunchConnectionJob(
        source: Source,
        autoConnectEnabled: Boolean,
        mac: String?,
        hasEnabledSensors: Boolean,
    ): Boolean =
        (source == Source.gatt_notify || source == Source.obd) &&
            autoConnectEnabled &&
            !mac.isNullOrBlank() &&
            hasEnabledSensors
}

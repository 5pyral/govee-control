package com.seamus.goveelight

data class LightScene(
    val name: String,
    val instance: String,
    val intValue: Int? = null,
    val paramId: Int? = null,
    val sceneId: Int? = null,
) {
    fun controlValue(): Any {
        if (paramId != null && sceneId != null) {
            return org.json.JSONObject()
                .put("paramId", paramId)
                .put("id", sceneId)
        }
        if (intValue != null) return intValue
        throw GoveeException("Scene $name has no documented control value.")
    }

    fun isWaveLike(): Boolean {
        val lower = name.lowercase()
        return lower.contains("wave") ||
            lower.contains("ocean") ||
            lower.contains("river") ||
            lower.contains("waterfall") ||
            lower.contains("flow")
    }
}

data class GoveeDevice(
    val id: String,
    val sku: String,
    val name: String,
    val lanIp: String? = null,
    val cloud: Boolean = false,
    val supportsPower: Boolean = true,
    val supportsBrightness: Boolean = true,
    val supportsColor: Boolean = true,
    val supportsColorTemp: Boolean = true,
    val supportsSegments: Boolean = false,
    val supportsScenes: Boolean = false,
    val supportsGradient: Boolean = false,
    val segments: List<Int> = emptyList(),
    val scenes: List<LightScene> = emptyList(),
    val brightnessMin: Int = 1,
    val brightnessMax: Int = 100,
    val kelvinMin: Int = 2000,
    val kelvinMax: Int = 9000,
) {
    val prefersLan: Boolean get() = !lanIp.isNullOrBlank()

    fun label(): String {
        val path = when {
            lanIp != null && cloud -> "LAN + cloud"
            lanIp != null -> "LAN"
            else -> "cloud"
        }
        return "$name · $sku · $path"
    }

    fun waveScene(): LightScene? = scenes.firstOrNull { it.name.equals("Wave", ignoreCase = true) }
        ?: scenes.firstOrNull { it.isWaveLike() }
}

data class DeviceState(
    val on: Boolean?,
    val brightness: Int?,
    val red: Int?,
    val green: Int?,
    val blue: Int?,
    val kelvin: Int?,
)

class GoveeException(message: String) : Exception(message)

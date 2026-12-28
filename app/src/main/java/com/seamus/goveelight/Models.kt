package com.seamus.goveelight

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

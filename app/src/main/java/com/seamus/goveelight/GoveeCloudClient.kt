package com.seamus.goveelight

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Official Govee Developer API (current OpenAPI).
 * Docs: https://developer.govee.com/reference/get-you-devices
 *       https://developer.govee.com/reference/control-you-devices
 *       https://developer.govee.com/reference/get-devices-status
 *       https://developer.govee.com/reference/get-light-scene
 *
 * Base: https://openapi.api.govee.com
 * Header: Govee-API-Key
 */
class GoveeCloudClient(private val apiKey: String) {

    fun listLights(): List<GoveeDevice> {
        val body = request("GET", "/router/api/v1/user/devices", null)
        val root = JSONObject(body)
        val code = root.optInt("code", 200)
        if (code != 200) {
            throw GoveeException(root.optString("message", root.optString("msg", "Cloud device list failed ($code)")))
        }
        val data = root.optJSONArray("data") ?: JSONArray()
        val devices = mutableListOf<GoveeDevice>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            parseDevice(item)?.let { devices += it }
        }
        return devices
    }

    fun queryState(device: GoveeDevice): DeviceState {
        val payload = JSONObject()
            .put("sku", device.sku)
            .put("device", device.id)
        val body = request(
            "POST",
            "/router/api/v1/device/state",
            JSONObject().put("requestId", UUID.randomUUID().toString()).put("payload", payload),
        )
        val root = JSONObject(body)
        val code = root.optInt("code", 200)
        if (code != 200) {
            throw GoveeException(root.optString("msg", root.optString("message", "Cloud state failed ($code)")))
        }
        val capabilities = root.optJSONObject("payload")?.optJSONArray("capabilities") ?: JSONArray()
        var on: Boolean? = null
        var brightness: Int? = null
        var rgb: Int? = null
        var kelvin: Int? = null
        for (i in 0 until capabilities.length()) {
            val cap = capabilities.optJSONObject(i) ?: continue
            val type = cap.optString("type")
            val instance = cap.optString("instance")
            val value = cap.optJSONObject("state")?.opt("value")
            when {
                type == "devices.capabilities.on_off" && instance == "powerSwitch" ->
                    on = asInt(value)?.let { it == 1 }
                type == "devices.capabilities.range" && instance == "brightness" ->
                    brightness = asInt(value)
                type == "devices.capabilities.color_setting" && instance == "colorRgb" ->
                    rgb = asInt(value)
                type == "devices.capabilities.color_setting" && instance == "colorTemperatureK" ->
                    kelvin = asInt(value)?.takeIf { it in 2000..9000 }
            }
        }
        return DeviceState(
            on = on,
            brightness = brightness,
            red = rgb?.let { (it shr 16) and 0xFF },
            green = rgb?.let { (it shr 8) and 0xFF },
            blue = rgb?.let { it and 0xFF },
            kelvin = kelvin,
        )
    }

    fun listDynamicScenes(device: GoveeDevice): List<LightScene> {
        val payload = JSONObject()
            .put("sku", device.sku)
            .put("device", device.id)
        val body = request(
            "POST",
            "/router/api/v1/device/scenes",
            JSONObject().put("requestId", UUID.randomUUID().toString()).put("payload", payload),
        )
        val root = JSONObject(body)
        val code = root.optInt("code", 200)
        if (code != 200) {
            throw GoveeException(root.optString("msg", root.optString("message", "Cloud scene list failed ($code)")))
        }
        val capabilities = root.optJSONObject("payload")?.optJSONArray("capabilities") ?: JSONArray()
        return parseScenes(capabilities, "lightScene")
    }

    fun turn(device: GoveeDevice, on: Boolean) {
        control(device, "devices.capabilities.on_off", "powerSwitch", if (on) 1 else 0)
    }

    fun brightness(device: GoveeDevice, value: Int) {
        val clamped = value.coerceIn(device.brightnessMin, device.brightnessMax)
        control(device, "devices.capabilities.range", "brightness", clamped)
    }

    fun color(device: GoveeDevice, red: Int, green: Int, blue: Int) {
        control(device, "devices.capabilities.color_setting", "colorRgb", packRgb(red, green, blue))
    }

    fun colorTemperature(device: GoveeDevice, kelvin: Int) {
        val clamped = kelvin.coerceIn(device.kelvinMin, device.kelvinMax)
        control(device, "devices.capabilities.color_setting", "colorTemperatureK", clamped)
    }

    fun segmentColor(device: GoveeDevice, segments: List<Int>, red: Int, green: Int, blue: Int) {
        if (segments.isEmpty()) throw GoveeException("No documented segments were selected.")
        val value = JSONObject()
            .put("segment", JSONArray(segments))
            .put("rgb", packRgb(red, green, blue))
        control(device, "devices.capabilities.segment_color_setting", "segmentedColorRgb", value)
    }

    fun applyScene(device: GoveeDevice, scene: LightScene) {
        control(device, "devices.capabilities.dynamic_scene", scene.instance, scene.controlValue())
    }

    fun gradient(device: GoveeDevice, on: Boolean) {
        control(device, "devices.capabilities.toggle", "gradientToggle", if (on) 1 else 0)
    }

    private fun control(device: GoveeDevice, type: String, instance: String, value: Any) {
        val capability = JSONObject()
            .put("type", type)
            .put("instance", instance)
            .put("value", value)
        val payload = JSONObject()
            .put("sku", device.sku)
            .put("device", device.id)
            .put("capability", capability)
        val body = request(
            "POST",
            "/router/api/v1/device/control",
            JSONObject().put("requestId", UUID.randomUUID().toString()).put("payload", payload),
        )
        val root = JSONObject(body)
        val code = root.optInt("code", 200)
        if (code != 200) {
            throw GoveeException(root.optString("msg", root.optString("message", "Cloud control failed ($code)")))
        }
    }

    private fun parseDevice(item: JSONObject): GoveeDevice? {
        val sku = item.optString("sku")
        val id = item.optString("device")
        if (sku.isBlank() || id.isBlank()) return null
        val type = item.optString("type")
        val capabilities = item.optJSONArray("capabilities") ?: JSONArray()
        var power = false
        var brightness = false
        var color = false
        var colorTemp = false
        var segments = false
        var scenes = false
        var gradient = false
        var segmentIds = emptyList<Int>()
        var brightnessMin = 1
        var brightnessMax = 100
        var kelvinMin = 2000
        var kelvinMax = 9000
        val staticScenes = mutableListOf<LightScene>()
        for (i in 0 until capabilities.length()) {
            val cap = capabilities.optJSONObject(i) ?: continue
            val capType = cap.optString("type")
            val instance = cap.optString("instance")
            val params = cap.optJSONObject("parameters")
            val range = params?.optJSONObject("range")
            when {
                capType == "devices.capabilities.on_off" && instance == "powerSwitch" -> power = true
                capType == "devices.capabilities.range" && instance == "brightness" -> {
                    brightness = true
                    brightnessMin = range?.optInt("min", 1) ?: 1
                    brightnessMax = range?.optInt("max", 100) ?: 100
                }
                capType == "devices.capabilities.color_setting" && instance == "colorRgb" -> color = true
                capType == "devices.capabilities.color_setting" && instance == "colorTemperatureK" -> {
                    colorTemp = true
                    kelvinMin = range?.optInt("min", 2000) ?: 2000
                    kelvinMax = range?.optInt("max", 9000) ?: 9000
                }
                capType == "devices.capabilities.segment_color_setting" && instance == "segmentedColorRgb" -> {
                    segments = true
                    segmentIds = parseSegmentIds(params)
                }
                capType == "devices.capabilities.dynamic_scene" &&
                    (instance == "lightScene" || instance == "diyScene" || instance == "snapshot") -> {
                    scenes = true
                    staticScenes += parseSceneOptions(cap, instance)
                }
                capType == "devices.capabilities.toggle" && instance == "gradientToggle" -> gradient = true
            }
        }
        val isLight = type == "devices.types.light" || power || brightness || color
        if (!isLight) return null
        val name = item.optString("deviceName").ifBlank { sku }
        return GoveeDevice(
            id = id,
            sku = sku,
            name = name,
            cloud = true,
            supportsPower = power || type == "devices.types.light",
            supportsBrightness = brightness,
            supportsColor = color,
            supportsColorTemp = colorTemp,
            supportsSegments = segments,
            supportsScenes = scenes || staticScenes.isNotEmpty(),
            supportsGradient = gradient,
            segments = segmentIds,
            scenes = staticScenes,
            brightnessMin = brightnessMin,
            brightnessMax = brightnessMax,
            kelvinMin = kelvinMin,
            kelvinMax = kelvinMax,
        )
    }

    private fun parseSegmentIds(params: JSONObject?): List<Int> {
        val fields = params?.optJSONArray("fields") ?: return (0..14).toList()
        for (i in 0 until fields.length()) {
            val field = fields.optJSONObject(i) ?: continue
            if (field.optString("fieldName") != "segment") continue
            val options = field.optJSONArray("options")
            if (options != null && options.length() > 0) {
                val ids = mutableListOf<Int>()
                for (j in 0 until options.length()) {
                    val option = options.optJSONObject(j)
                    val value = option?.opt("value") ?: options.opt(j)
                    asInt(value)?.let { ids += it }
                }
                if (ids.isNotEmpty()) return ids
            }
            val elementRange = field.optJSONObject("elementRange")
            if (elementRange != null) {
                val min = elementRange.optInt("min", 0)
                val max = elementRange.optInt("max", 14)
                if (max >= min) return (min..max).toList()
            }
        }
        return (0..14).toList()
    }

    private fun parseScenes(capabilities: JSONArray, defaultInstance: String): List<LightScene> {
        val scenes = mutableListOf<LightScene>()
        for (i in 0 until capabilities.length()) {
            val cap = capabilities.optJSONObject(i) ?: continue
            val instance = cap.optString("instance").ifBlank { defaultInstance }
            if (cap.optString("type") != "devices.capabilities.dynamic_scene" &&
                instance != defaultInstance
            ) {
                continue
            }
            scenes += parseSceneOptions(cap, instance)
        }
        return scenes
    }

    private fun parseSceneOptions(cap: JSONObject, instance: String): List<LightScene> {
        val options = cap.optJSONObject("parameters")?.optJSONArray("options") ?: return emptyList()
        val scenes = mutableListOf<LightScene>()
        for (i in 0 until options.length()) {
            val option = options.optJSONObject(i) ?: continue
            val name = option.optString("name")
            if (name.isBlank()) continue
            when (val value = option.opt("value")) {
                is JSONObject -> {
                    val paramId = asInt(value.opt("paramId"))
                    val sceneId = asInt(value.opt("id"))
                    if (paramId != null && sceneId != null) {
                        scenes += LightScene(name = name, instance = instance, paramId = paramId, sceneId = sceneId)
                    }
                }
                else -> asInt(value)?.let { scenes += LightScene(name = name, instance = instance, intValue = it) }
            }
        }
        return scenes
    }

    private fun request(method: String, path: String, json: JSONObject?): String {
        if (apiKey.isBlank()) throw GoveeException("Enter a Govee API key for cloud control.")
        val connection = (URL("$BASE$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Govee-API-Key", apiKey)
            doInput = true
            if (json != null) {
                doOutput = true
                outputStream.use { it.write(json.toString().toByteArray(StandardCharsets.UTF_8)) }
            }
        }
        return try {
            val stream = if (connection.responseCode in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream ?: connection.inputStream
            }
            val text = BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }
            when (connection.responseCode) {
                401 -> throw GoveeException("Cloud API rejected the API key (401).")
                429 -> throw GoveeException("Cloud API rate limit reached (429). Wait and try again.")
            }
            if (connection.responseCode !in 200..299) {
                throw GoveeException("Cloud API HTTP ${connection.responseCode}: $text")
            }
            text
        } finally {
            connection.disconnect()
        }
    }

    private fun asInt(value: Any?): Int? = when (value) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull()
        else -> null
    }

    companion object {
        const val BASE = "https://openapi.api.govee.com"

        fun packRgb(red: Int, green: Int, blue: Int): Int =
            ((red.coerceIn(0, 255) and 0xFF) shl 16) or
                ((green.coerceIn(0, 255) and 0xFF) shl 8) or
                (blue.coerceIn(0, 255) and 0xFF)
    }
}

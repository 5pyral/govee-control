package com.seamus.goveelight

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val lan by lazy { GoveeLanClient(this) }

    private lateinit var statusText: TextView
    private lateinit var apiKeyInput: EditText
    private lateinit var lanIpInput: EditText
    private lateinit var deviceSpinner: Spinner
    private lateinit var deviceDetailText: TextView
    private lateinit var brightnessLabel: TextView
    private lateinit var brightnessSeek: SeekBar
    private lateinit var redLabel: TextView
    private lateinit var greenLabel: TextView
    private lateinit var blueLabel: TextView
    private lateinit var redSeek: SeekBar
    private lateinit var greenSeek: SeekBar
    private lateinit var blueSeek: SeekBar
    private lateinit var kelvinLabel: TextView
    private lateinit var kelvinSeek: SeekBar

    private var devices: List<GoveeDevice> = emptyList()
    private var selected: GoveeDevice? = null
    private var suppressBrightness = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        apiKeyInput = findViewById(R.id.apiKeyInput)
        lanIpInput = findViewById(R.id.lanIpInput)
        deviceSpinner = findViewById(R.id.deviceSpinner)
        deviceDetailText = findViewById(R.id.deviceDetailText)
        brightnessLabel = findViewById(R.id.brightnessLabel)
        brightnessSeek = findViewById(R.id.brightnessSeek)
        redLabel = findViewById(R.id.redLabel)
        greenLabel = findViewById(R.id.greenLabel)
        blueLabel = findViewById(R.id.blueLabel)
        redSeek = findViewById(R.id.redSeek)
        greenSeek = findViewById(R.id.greenSeek)
        blueSeek = findViewById(R.id.blueSeek)
        kelvinLabel = findViewById(R.id.kelvinLabel)
        kelvinSeek = findViewById(R.id.kelvinSeek)

        val prefs = prefs()
        apiKeyInput.setText(prefs.getString(KEY_API, "").orEmpty())
        lanIpInput.setText(prefs.getString(KEY_LAN_IP, "").orEmpty())

        findViewById<Button>(R.id.saveKeyButton).setOnClickListener { saveKey() }
        findViewById<Button>(R.id.discoverButton).setOnClickListener { discover() }
        findViewById<Button>(R.id.powerOnButton).setOnClickListener { setPower(true) }
        findViewById<Button>(R.id.powerOffButton).setOnClickListener { setPower(false) }
        findViewById<Button>(R.id.applyColorButton).setOnClickListener { applyColor() }
        findViewById<Button>(R.id.applyKelvinButton).setOnClickListener { applyKelvin() }
        findViewById<Button>(R.id.refreshStateButton).setOnClickListener { refreshState() }

        bindSeekLabels()
        addPresets()
        bindDeviceSpinner()
        updateControlEnablement()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    private fun saveKey() {
        val key = apiKeyInput.text.toString().trim()
        prefs().edit().putString(KEY_API, key).apply()
        setStatus(getString(R.string.key_saved))
    }

    private fun discover() {
        val extraIp = lanIpInput.text.toString().trim()
        val apiKey = apiKeyInput.text.toString().trim()
        prefs().edit().putString(KEY_LAN_IP, extraIp).putString(KEY_API, apiKey).apply()
        setStatus("Scanning LAN" + if (apiKey.isNotBlank()) " and cloud…" else "…")
        io.execute {
            val notes = mutableListOf<String>()
            val lanDevices = try {
                lan.discover(extraIp = extraIp.ifBlank { null })
            } catch (error: Exception) {
                notes += "LAN scan failed: ${error.message}"
                emptyList()
            }
            val cloudDevices = if (apiKey.isBlank()) {
                emptyList()
            } else {
                try {
                    GoveeCloudClient(apiKey).listLights()
                } catch (error: Exception) {
                    notes += "Cloud list failed: ${error.message}"
                    emptyList()
                }
            }
            val merged = mergeDevices(lanDevices, cloudDevices)
            main.post {
                devices = merged
                bindDeviceSpinner()
                val summary = when {
                    merged.isEmpty() -> "No devices found. Enable LAN Control on the light, stay on the same Wi-Fi, or save an API key."
                    else -> "Found ${merged.size} device(s): ${lanDevices.size} LAN, ${cloudDevices.size} cloud."
                }
                setStatus((listOf(summary) + notes).joinToString(" "))
            }
        }
    }

    private fun setPower(on: Boolean) {
        val device = requireDevice() ?: return
        runControl("Power ${if (on) "on" else "off"}") { path ->
            when (path) {
                Path.LAN -> lan.turn(device.lanIp!!, on)
                Path.CLOUD -> GoveeCloudClient(currentApiKey()).turn(device, on)
            }
        }
    }

    private fun applyBrightness(value: Int) {
        val device = requireDevice() ?: return
        runControl("Brightness $value%") { path ->
            when (path) {
                Path.LAN -> lan.brightness(device.lanIp!!, value)
                Path.CLOUD -> GoveeCloudClient(currentApiKey()).brightness(device, value)
            }
        }
    }

    private fun applyColor() {
        val device = requireDevice() ?: return
        val r = redSeek.progress
        val g = greenSeek.progress
        val b = blueSeek.progress
        runControl("Color rgb($r,$g,$b)") { path ->
            when (path) {
                Path.LAN -> lan.color(device.lanIp!!, r, g, b)
                Path.CLOUD -> GoveeCloudClient(currentApiKey()).color(device, r, g, b)
            }
        }
    }

    private fun applyKelvin() {
        val device = requireDevice() ?: return
        val kelvin = kelvinSeek.progress + 2000
        runControl("Color temperature ${kelvin}K") { path ->
            when (path) {
                Path.LAN -> lan.colorTemperature(device.lanIp!!, kelvin)
                Path.CLOUD -> GoveeCloudClient(currentApiKey()).colorTemperature(device, kelvin)
            }
        }
    }

    private fun refreshState() {
        val device = requireDevice() ?: return
        setStatus("Reading state for ${device.name}…")
        io.execute {
            try {
                val (state, path) = readState(device)
                main.post {
                    applyStateToUi(state)
                    setStatus("State via $path: ${formatState(state)}")
                }
            } catch (error: Exception) {
                main.post { setStatus("State failed: ${error.message}") }
            }
        }
    }

    private fun runControl(label: String, action: (Path) -> Unit) {
        val device = requireDevice() ?: return
        setStatus("$label…")
        io.execute {
            try {
                val path = sendWithFallback(device, action)
                main.post { setStatus("$label sent via $path") }
            } catch (error: Exception) {
                main.post { setStatus("$label failed: ${error.message}") }
            }
        }
    }

    private fun sendWithFallback(device: GoveeDevice, action: (Path) -> Unit): String {
        if (device.prefersLan) {
            try {
                action(Path.LAN)
                return "LAN ${device.lanIp}"
            } catch (lanError: Exception) {
                if (device.cloud && currentApiKey().isNotBlank()) {
                    action(Path.CLOUD)
                    return "cloud fallback after LAN error: ${lanError.message}"
                }
                throw lanError
            }
        }
        if (device.cloud && currentApiKey().isNotBlank()) {
            action(Path.CLOUD)
            return "cloud"
        }
        throw GoveeException("No LAN address or API key available for this device.")
    }

    private fun readState(device: GoveeDevice): Pair<DeviceState, String> {
        if (device.prefersLan) {
            try {
                val lanState = lan.queryStatus(device.lanIp!!)
                if (lanState != null) return lanState to "LAN"
            } catch (_: Exception) {
                // Fall through to cloud when the LAN query is unavailable.
            }
        }
        if (device.cloud && currentApiKey().isNotBlank()) {
            return GoveeCloudClient(currentApiKey()).queryState(device) to "cloud"
        }
        throw GoveeException("Could not read device state over LAN or cloud.")
    }

    private fun mergeDevices(lanDevices: List<GoveeDevice>, cloudDevices: List<GoveeDevice>): List<GoveeDevice> {
        val byId = linkedMapOf<String, GoveeDevice>()
        lanDevices.forEach { byId[normalizeId(it.id)] = it }
        cloudDevices.forEach { cloud ->
            val key = normalizeId(cloud.id)
            val lan = byId[key]
            byId[key] = if (lan == null) {
                cloud
            } else {
                lan.copy(
                    name = cloud.name.ifBlank { lan.name },
                    sku = cloud.sku.ifBlank { lan.sku },
                    cloud = true,
                    supportsPower = cloud.supportsPower,
                    supportsBrightness = cloud.supportsBrightness,
                    supportsColor = cloud.supportsColor,
                    supportsColorTemp = cloud.supportsColorTemp,
                    brightnessMin = cloud.brightnessMin,
                    brightnessMax = cloud.brightnessMax,
                    kelvinMin = cloud.kelvinMin,
                    kelvinMax = cloud.kelvinMax,
                )
            }
        }
        return byId.values.toList()
    }

    private fun bindDeviceSpinner() {
        val labels = if (devices.isEmpty()) listOf("No devices") else devices.map { it.label() }
        deviceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        deviceSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selected = devices.getOrNull(position)
                updateControlEnablement()
                selected?.let { refreshState() }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {
                selected = null
                updateControlEnablement()
            }
        }
        if (devices.isEmpty()) {
            selected = null
            deviceDetailText.text = getString(R.string.no_device)
        }
    }

    private fun updateControlEnablement() {
        val device = selected
        val enabled = device != null
        findViewById<Button>(R.id.powerOnButton).isEnabled = enabled && device?.supportsPower != false
        findViewById<Button>(R.id.powerOffButton).isEnabled = enabled && device?.supportsPower != false
        brightnessSeek.isEnabled = enabled && device?.supportsBrightness != false
        findViewById<Button>(R.id.applyColorButton).isEnabled = enabled && device?.supportsColor != false
        findViewById<Button>(R.id.applyKelvinButton).isEnabled = enabled && device?.supportsColorTemp != false
        findViewById<Button>(R.id.refreshStateButton).isEnabled = enabled
        deviceDetailText.text = device?.let {
            val path = when {
                it.prefersLan && it.cloud -> "Uses LAN ${it.lanIp}, cloud fallback"
                it.prefersLan -> "Uses LAN ${it.lanIp}"
                else -> "Uses Govee cloud API"
            }
            "${it.name} (${it.sku} / ${it.id}). $path"
        } ?: getString(R.string.no_device)
    }

    private fun applyStateToUi(state: DeviceState) {
        state.brightness?.let { value ->
            suppressBrightness = true
            brightnessSeek.progress = (value - 1).coerceIn(0, 99)
            brightnessLabel.text = "Brightness $value%"
            suppressBrightness = false
        }
        state.red?.let { redSeek.progress = it }
        state.green?.let { greenSeek.progress = it }
        state.blue?.let { blueSeek.progress = it }
        state.kelvin?.let { kelvin ->
            kelvinSeek.progress = (kelvin - 2000).coerceIn(0, 7000)
        }
        updateRgbLabels()
        kelvinLabel.text = "Color temperature ${kelvinSeek.progress + 2000}K"
    }

    private fun bindSeekLabels() {
        brightnessSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                brightnessLabel.text = "Brightness ${progress + 1}%"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (!suppressBrightness) applyBrightness(brightnessSeek.progress + 1)
            }
        })
        val rgbListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updateRgbLabels()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        }
        redSeek.setOnSeekBarChangeListener(rgbListener)
        greenSeek.setOnSeekBarChangeListener(rgbListener)
        blueSeek.setOnSeekBarChangeListener(rgbListener)
        kelvinSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                kelvinLabel.text = "Color temperature ${progress + 2000}K"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        updateRgbLabels()
    }

    private fun addPresets() {
        val row = findViewById<LinearLayout>(R.id.presetRow)
        val presets = listOf(
            Triple(255, 0, 0) to R.color.preset_red,
            Triple(0, 180, 0) to R.color.preset_green,
            Triple(0, 80, 255) to R.color.preset_blue,
            Triple(255, 255, 255) to R.color.preset_white,
            Triple(255, 180, 80) to R.color.preset_warm,
            Triple(255, 120, 0) to R.color.preset_orange,
            Triple(140, 0, 180) to R.color.preset_purple,
            Triple(0, 180, 200) to R.color.preset_cyan,
        )
        val size = (36 * resources.displayMetrics.density).toInt()
        val margin = (6 * resources.displayMetrics.density).toInt()
        presets.forEach { (rgb, _) ->
            val swatch = View(this)
            val params = LinearLayout.LayoutParams(size, size).apply { marginEnd = margin }
            swatch.layoutParams = params
            swatch.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(android.graphics.Color.rgb(rgb.first, rgb.second, rgb.third))
                setStroke((2 * resources.displayMetrics.density).toInt(), 0x66FFFFFF)
            }
            swatch.setOnClickListener {
                redSeek.progress = rgb.first
                greenSeek.progress = rgb.second
                blueSeek.progress = rgb.third
                applyColor()
            }
            row.addView(swatch)
        }
    }

    private fun updateRgbLabels() {
        redLabel.text = "Red ${redSeek.progress}"
        greenLabel.text = "Green ${greenSeek.progress}"
        blueLabel.text = "Blue ${blueSeek.progress}"
    }

    private fun requireDevice(): GoveeDevice? {
        val device = selected
        if (device == null) setStatus(getString(R.string.need_device))
        return device
    }

    private fun currentApiKey(): String {
        val typed = apiKeyInput.text.toString().trim()
        return typed.ifBlank { prefs().getString(KEY_API, "").orEmpty() }
    }

    private fun prefs() = getSharedPreferences("govee_light", MODE_PRIVATE)

    private fun setStatus(message: String) {
        statusText.text = message
    }

    private fun formatState(state: DeviceState): String {
        val parts = mutableListOf<String>()
        state.on?.let { parts += if (it) "on" else "off" }
        state.brightness?.let { parts += "$it%" }
        if (state.kelvin != null) {
            parts += "${state.kelvin}K"
        } else if (state.red != null && state.green != null && state.blue != null) {
            parts += "rgb(${state.red},${state.green},${state.blue})"
        }
        return if (parts.isEmpty()) "no values" else parts.joinToString(", ")
    }

    private fun normalizeId(id: String): String = id.replace(":", "").uppercase()

    private enum class Path { LAN, CLOUD }

    companion object {
        private const val KEY_API = "api_key"
        private const val KEY_LAN_IP = "lan_ip"
    }
}

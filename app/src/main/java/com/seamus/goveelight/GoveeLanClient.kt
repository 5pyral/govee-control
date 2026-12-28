package com.seamus.goveelight

import android.content.Context
import android.net.wifi.WifiManager
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets

/**
 * Official Govee LAN API over UDP.
 * Docs: https://app-h5.govee.com/user-manual/wlan-guide
 *
 * Scan: multicast 239.255.255.250:4001
 * Scan/status replies: client listens on UDP 4002
 * Control: unicast to device IP port 4003
 */
class GoveeLanClient(context: Context) {
    private val appContext = context.applicationContext

    fun discover(timeoutMs: Int = 3000, extraIp: String? = null): List<GoveeDevice> {
        val found = linkedMapOf<String, GoveeDevice>()
        withMulticastLock {
            MulticastSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.soTimeout = 400
                socket.bind(InetSocketAddress(LISTEN_PORT))
                val group = InetAddress.getByName(MULTICAST_ADDRESS)
                socket.joinGroup(group)
                try {
                    val scan = scanPayload()
                    send(socket, scan, group, SCAN_PORT)
                    if (!extraIp.isNullOrBlank()) {
                        send(socket, scan, InetAddress.getByName(extraIp.trim()), SCAN_PORT)
                    }
                    val deadline = System.currentTimeMillis() + timeoutMs
                    val buf = ByteArray(2048)
                    while (System.currentTimeMillis() < deadline) {
                        val packet = DatagramPacket(buf, buf.size)
                        try {
                            socket.receive(packet)
                        } catch (_: SocketTimeoutException) {
                            continue
                        }
                        parseScan(packet)?.let { device ->
                            found[device.id] = device
                        }
                    }
                } finally {
                    runCatching { socket.leaveGroup(group) }
                }
            }
        }
        if (found.isEmpty() && !extraIp.isNullOrBlank()) {
            val ip = extraIp.trim()
            found[ip] = GoveeDevice(
                id = ip,
                sku = "LAN",
                name = "LAN $ip",
                lanIp = ip,
            )
        }
        return found.values.toList()
    }

    fun queryStatus(ip: String, timeoutMs: Int = 2000): DeviceState? {
        var state: DeviceState? = null
        withMulticastLock {
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.soTimeout = 400
                socket.bind(InetSocketAddress(LISTEN_PORT))
                send(socket, command("devStatus", JSONObject()), InetAddress.getByName(ip), CONTROL_PORT)
                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < deadline) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val parsed = parseStatus(packet) ?: continue
                    state = parsed
                    break
                }
            }
        }
        return state
    }

    fun turn(ip: String, on: Boolean) {
        sendControl(ip, command("turn", JSONObject().put("value", if (on) 1 else 0)))
    }

    fun brightness(ip: String, value: Int) {
        val clamped = value.coerceIn(1, 100)
        sendControl(ip, command("brightness", JSONObject().put("value", clamped)))
    }

    fun color(ip: String, red: Int, green: Int, blue: Int) {
        val data = JSONObject()
            .put(
                "color",
                JSONObject()
                    .put("r", red.coerceIn(0, 255))
                    .put("g", green.coerceIn(0, 255))
                    .put("b", blue.coerceIn(0, 255)),
            )
            .put("colorTemInKelvin", 0)
        sendControl(ip, command("colorwc", data))
    }

    fun colorTemperature(ip: String, kelvin: Int) {
        val data = JSONObject()
            .put("color", JSONObject().put("r", 0).put("g", 0).put("b", 0))
            .put("colorTemInKelvin", kelvin.coerceIn(2000, 9000))
        sendControl(ip, command("colorwc", data))
    }

    private fun sendControl(ip: String, payload: ByteArray) {
        DatagramSocket().use { socket ->
            send(socket, payload, InetAddress.getByName(ip), CONTROL_PORT)
        }
    }

    private fun send(socket: DatagramSocket, payload: ByteArray, address: InetAddress, port: Int) {
        socket.send(DatagramPacket(payload, payload.size, address, port))
    }

    private fun scanPayload(): ByteArray =
        command("scan", JSONObject().put("account_topic", "reserve"))

    private fun command(cmd: String, data: JSONObject): ByteArray {
        val msg = JSONObject().put("cmd", cmd).put("data", data)
        return JSONObject().put("msg", msg).toString().toByteArray(StandardCharsets.UTF_8)
    }

    private fun parseScan(packet: DatagramPacket): GoveeDevice? {
        val json = parseMsg(packet) ?: return null
        if (json.optString("cmd") != "scan") return null
        val data = json.optJSONObject("data") ?: return null
        val ip = data.optString("ip").ifBlank { packet.address.hostAddress ?: return null }
        val id = data.optString("device").ifBlank { ip }
        val sku = data.optString("sku").ifBlank { "Govee" }
        return GoveeDevice(
            id = id,
            sku = sku,
            name = sku,
            lanIp = ip,
        )
    }

    private fun parseStatus(packet: DatagramPacket): DeviceState? {
        val json = parseMsg(packet) ?: return null
        if (json.optString("cmd") != "devStatus") return null
        val data = json.optJSONObject("data") ?: return null
        val color = data.optJSONObject("color")
        val kelvin = data.optInt("colorTemInKelvin", 0)
        return DeviceState(
            on = data.optInt("onOff", -1).takeIf { it == 0 || it == 1 }?.let { it == 1 },
            brightness = data.optInt("brightness", -1).takeIf { it in 1..100 },
            red = color?.optInt("r"),
            green = color?.optInt("g"),
            blue = color?.optInt("b"),
            kelvin = kelvin.takeIf { it in 2000..9000 },
        )
    }

    private fun parseMsg(packet: DatagramPacket): JSONObject? {
        return try {
            val text = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
            JSONObject(text).optJSONObject("msg")
        } catch (_: Exception) {
            null
        }
    }

    private inline fun <T> withMulticastLock(block: () -> T): T {
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("govee-lan").apply {
            setReferenceCounted(false)
            acquire()
        }
        return try {
            block()
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    companion object {
        const val MULTICAST_ADDRESS = "239.255.255.250"
        const val SCAN_PORT = 4001
        const val LISTEN_PORT = 4002
        const val CONTROL_PORT = 4003
    }
}

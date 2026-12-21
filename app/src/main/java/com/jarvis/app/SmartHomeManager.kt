package com.jarvis.app

import com.jarvis.app.data.preferences.AppPreferences
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class SmartHomeDevice(
    val id: String,
    val name: String,
    val label: String,
    val room: String,
    val manufacturer: String,
    val deviceType: String,
    val capabilities: List<String>,
    val componentForCapability: Map<String, String> = emptyMap()
) {
    val displayName: String
        get() = when {
            label.isNotBlank() -> label
            name.isNotBlank() -> name
            else -> "Unnamed device"
        }
}

data class SmartHomeScene(
    val id: String,
    val name: String
)

data class SmartHomeStatus(
    val device: SmartHomeDevice,
    val summary: String,
    val raw: JSONObject
)

class SmartHomeManager(
    private val preferences: AppPreferences
) {
    companion object {
        private const val BASE_URL = "https://api.smartthings.com/v1"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val NAME_STOP_WORDS = setOf("the", "a", "an")
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun isConfigured(): Boolean = preferences.smartThingsToken.isNotBlank()

    fun listDevices(): Result<List<SmartHomeDevice>> = runCatching {
        val items = fetchItems("/devices")
        val rooms = runCatching { listRooms(items) }.getOrElse { emptyMap() }
        buildList {
            for (item in items) {
                val id = item.optString("deviceId", "")
                if (id.isBlank()) continue
                val roomId = item.optString("roomId", "")
                val capabilities = mutableListOf<String>()
                val componentForCapability = mutableMapOf<String, String>()
                val components = item.optJSONArray("components") ?: JSONArray()
                for (componentIndex in 0 until components.length()) {
                    val component = components.optJSONObject(componentIndex) ?: continue
                    val componentId = component.optString("id", "main").ifBlank { "main" }
                    val componentCapabilities = component.optJSONArray("capabilities") ?: JSONArray()
                    for (capabilityIndex in 0 until componentCapabilities.length()) {
                        val capability = componentCapabilities.optJSONObject(capabilityIndex) ?: continue
                        val capabilityId = capability.optString("id", "")
                        if (capabilityId.isBlank()) continue
                        capabilities.add(capabilityId)
                        if (!componentForCapability.containsKey(capabilityId)) {
                            componentForCapability[capabilityId] = componentId
                        }
                    }
                }
                add(
                    SmartHomeDevice(
                        id = id,
                        name = item.optString("name", ""),
                        label = item.optString("label", ""),
                        room = rooms[roomId].orEmpty(),
                        manufacturer = item.optString("manufacturerName", ""),
                        deviceType = item.optString("deviceTypeName", ""),
                        capabilities = capabilities.distinct().sorted(),
                        componentForCapability = componentForCapability
                    )
                )
            }
        }.sortedWith(compareBy({ it.room.lowercase() }, { it.displayName.lowercase() }))
    }

    fun listScenes(): Result<List<SmartHomeScene>> = runCatching {
        val items = fetchItems("/scenes")
        buildList {
            for (item in items) {
                val id = item.optString("sceneId", "").ifBlank { item.optString("id", "") }
                val name = item.optString("sceneName", "").ifBlank { item.optString("name", "") }
                if (id.isNotBlank() && name.isNotBlank()) add(SmartHomeScene(id, name))
            }
        }.sortedBy { it.name.lowercase() }
    }

    fun getStatus(deviceQuery: String): Result<SmartHomeStatus> = runCatching {
        val device = resolveDevice(deviceQuery)
        val raw = requestJson("GET", "/devices/${device.id}/status")
        SmartHomeStatus(device, summarizeStatus(device, raw), raw)
    }

    fun controlDevice(deviceQuery: String, action: String, value: String? = null): Result<String> = runCatching {
        val device = resolveDevice(deviceQuery)
        val baseCommand = buildCommand(device, action.trim().lowercase(), value?.trim().orEmpty())
        val command = baseCommand.copy(
            component = device.componentForCapability[baseCommand.capability] ?: "main"
        )
        sendCommand(device.id, command)
        "Sent '${command.command}' to ${device.displayName}${if (device.room.isNotBlank()) " in ${device.room}" else ""}."
    }

    fun runScene(sceneQuery: String): Result<String> = runCatching {
        val scene = resolveScene(sceneQuery)
        requestJson("POST", "/scenes/${scene.id}/execute")
        "Started SmartThings scene '${scene.name}'."
    }

    fun resolveDevice(query: String): SmartHomeDevice {
        val devices = listDevices().getOrThrow()
        if (devices.isEmpty()) throw IllegalStateException("No SmartThings devices were found in this account.")
        val clean = normalizeName(query)
        if (clean.isBlank()) throw IllegalArgumentException("A device name or room is required.")

        devices.firstOrNull { it.id == query.trim() }?.let { return it }
        devices.firstOrNull { normalizeName(it.displayName) == clean }?.let { return it }
        devices.firstOrNull { normalizeName(it.name) == clean }?.let { return it }

        val matches = devices.filter {
            matchesQuery(query, "${it.room} ${it.displayName} ${it.name} ${it.manufacturer} ${it.deviceType}")
        }.distinctBy { it.id }

        if (matches.isEmpty()) {
            val queryWords = clean.split(' ').toSet()
            if (queryWords.any { it == "tv" || it == "television" }) {
                val tvMatches = devices.filter { device ->
                    device.deviceType.contains("tv", ignoreCase = true) ||
                        device.capabilities.any {
                            it == "tvChannel" || it == "mediaInputSource" || it == "samsungvd.remoteControl"
                        }
                }.distinctBy { it.id }
                if (tvMatches.size == 1) return tvMatches.first()
                if (tvMatches.size > 1) {
                    throw IllegalArgumentException(
                        "Multiple TVs matched '$query': " +
                            tvMatches.joinToString(", ") {
                                "${it.displayName}${if (it.room.isNotBlank()) " (${it.room})" else ""}"
                            } + ". Please be more specific."
                    )
                }
            }
            throw IllegalArgumentException(
                "No SmartThings device matched '$query'. Available devices: " +
                    devices.take(20).joinToString(", ") { it.displayName }
            )
        }
        if (matches.size > 1) {
            throw IllegalArgumentException(
                "Multiple SmartThings devices matched '$query': " +
                    matches.joinToString(", ") { "${it.displayName}${if (it.room.isNotBlank()) " (${it.room})" else ""}" } +
                    ". Please be more specific."
            )
        }
        return matches.first()
    }

    private fun resolveScene(query: String): SmartHomeScene {
        val scenes = listScenes().getOrThrow()
        if (scenes.isEmpty()) throw IllegalStateException("No SmartThings scenes were found in this account.")
        val clean = normalizeName(query)
        if (clean.isBlank()) throw IllegalArgumentException("A scene name is required.")
        scenes.firstOrNull { it.id == query.trim() }?.let { return it }
        scenes.firstOrNull { normalizeName(it.name) == clean }?.let { return it }
        val matches = scenes.filter { matchesQuery(query, it.name) }.distinctBy { it.id }
        if (matches.isEmpty()) {
            throw IllegalArgumentException(
                "No SmartThings scene matched '$query'. Available scenes: " +
                    scenes.joinToString(", ") { it.name }
            )
        }
        if (matches.size > 1) {
            throw IllegalArgumentException(
                "Multiple SmartThings scenes matched '$query': " +
                    matches.joinToString(", ") { it.name } + ". Please be more specific."
            )
        }
        return matches.first()
    }

    private fun normalizeName(value: String): String {
        return value.lowercase()
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .split(' ')
            .asSequence()
            .filter { it.isNotBlank() && it !in NAME_STOP_WORDS }
            .map { word ->
                if (word.length > 3 && word.endsWith("s") && !word.endsWith("ss")) word.dropLast(1) else word
            }
            .joinToString(" ")
    }

    private fun matchesQuery(query: String, candidate: String): Boolean {
        val queryWords = normalizeName(query).split(' ').filter { it.isNotBlank() }
        if (queryWords.isEmpty()) return false
        val candidateText = normalizeName(candidate)
        return queryWords.all { candidateText.contains(it) }
    }

    private fun listRooms(devices: List<JSONObject>): Map<String, String> {
        val locationIds = devices.mapNotNull { device ->
            device.optString("locationId", "").takeIf { it.isNotBlank() }
        }.distinct()
        if (locationIds.isEmpty()) return emptyMap()

        val rooms = mutableMapOf<String, String>()
        for (locationId in locationIds) {
            val items = runCatching {
                fetchItems("/locations/$locationId/rooms")
            }.getOrElse { emptyList() }
            for (item in items) {
                val id = item.optString("roomId", "")
                val name = item.optString("name", "")
                if (id.isNotBlank() && name.isNotBlank()) rooms[id] = name
            }
        }
        return rooms
    }

    private data class DeviceCommand(
        val capability: String,
        val command: String,
        val arguments: JSONArray = JSONArray(),
        val component: String = "main"
    )

    private fun buildCommand(device: SmartHomeDevice, action: String, value: String): DeviceCommand {
        fun requireCapability(capability: String) {
            if (capability !in device.capabilities) {
                throw IllegalArgumentException(
                    "${device.displayName} does not support '$capability'. " +
                        "Supported capabilities: ${device.capabilities.joinToString(", ").ifBlank { "none" }}."
                )
            }
        }

        fun requireAnyCapability(vararg candidates: String): String {
            return candidates.firstOrNull { it in device.capabilities }
                ?: throw IllegalArgumentException(
                    "${device.displayName} does not support ${candidates.joinToString(" or ")}. " +
                        "Supported capabilities: ${device.capabilities.joinToString(", ").ifBlank { "none" }}."
                )
        }

        fun numericValue(label: String): Double {
            return value.toDoubleOrNull()
                ?: throw IllegalArgumentException("A numeric $label is required for '$action'.")
        }

        fun integerValue(label: String, min: Int, max: Int): Int {
            val number = value.toIntOrNull()
                ?: throw IllegalArgumentException("A whole-number $label is required for '$action'.")
            if (number !in min..max) throw IllegalArgumentException("$label must be between $min and $max.")
            return number
        }

        return when (action) {
            "on", "turn_on", "switch_on", "power_on" -> {
                requireCapability("switch")
                DeviceCommand("switch", "on")
            }
            "off", "turn_off", "switch_off", "power_off" -> {
                requireCapability("switch")
                DeviceCommand("switch", "off")
            }
            "toggle" -> {
                requireCapability("switch")
                DeviceCommand("switch", if (currentSwitchState(device) == "on") "off" else "on")
            }
            "level", "dim", "brightness", "set_level", "set_brightness" -> {
                requireCapability("switchLevel")
                DeviceCommand("switchLevel", "setLevel", JSONArray().put(integerValue("level", 0, 100)))
            }
            "color_temperature", "set_color_temperature", "warm", "cool" -> {
                requireCapability("colorTemperature")
                DeviceCommand(
                    "colorTemperature",
                    "setColorTemperature",
                    JSONArray().put(integerValue("color temperature in Kelvin", 1_000, 30_000))
                )
            }
            "hue", "set_hue" -> {
                requireCapability("colorControl")
                DeviceCommand("colorControl", "setHue", JSONArray().put(numericValue("hue").coerceIn(0.0, 100.0)))
            }
            "saturation", "set_saturation" -> {
                requireCapability("colorControl")
                DeviceCommand(
                    "colorControl",
                    "setSaturation",
                    JSONArray().put(numericValue("saturation").coerceIn(0.0, 100.0))
                )
            }
            "set_color", "color" -> {
                requireCapability("colorControl")
                val parts = value.split(",", " ", ";").mapNotNull { it.trim().toDoubleOrNull() }
                if (parts.size < 2) {
                    throw IllegalArgumentException("Color requires hue and saturation, for example '45,80'.")
                }
                DeviceCommand(
                    "colorControl",
                    "setColor",
                    JSONArray().put(JSONObject().apply {
                        put("hue", parts[0].coerceIn(0.0, 100.0))
                        put("saturation", parts[1].coerceIn(0.0, 100.0))
                    })
                )
            }
            "lock" -> {
                requireCapability("lock")
                DeviceCommand("lock", "lock")
            }
            "unlock" -> {
                requireCapability("lock")
                DeviceCommand("lock", "unlock")
            }
            "open" -> {
                requireCapability("doorControl")
                DeviceCommand("doorControl", "open")
            }
            "close" -> {
                requireCapability("doorControl")
                DeviceCommand("doorControl", "close")
            }
            "play" -> {
                requireCapability("mediaPlayback")
                DeviceCommand("mediaPlayback", "play")
            }
            "pause" -> {
                requireCapability("mediaPlayback")
                DeviceCommand("mediaPlayback", "pause")
            }
            "stop" -> {
                requireCapability("mediaPlayback")
                DeviceCommand("mediaPlayback", "stop")
            }
            "rewind" -> {
                requireCapability("mediaPlayback")
                DeviceCommand("mediaPlayback", "rewind")
            }
            "fast_forward", "forward" -> {
                requireCapability("mediaPlayback")
                DeviceCommand("mediaPlayback", "fastForward")
            }
            "next", "next_track" -> {
                requireCapability("mediaTrackControl")
                DeviceCommand("mediaTrackControl", "nextTrack")
            }
            "previous", "previous_track" -> {
                requireCapability("mediaTrackControl")
                DeviceCommand("mediaTrackControl", "previousTrack")
            }
            "volume", "set_volume" -> {
                requireCapability("audioVolume")
                DeviceCommand("audioVolume", "setVolume", JSONArray().put(integerValue("volume", 0, 100)))
            }
            "volume_up", "increase_volume" -> {
                requireCapability("audioVolume")
                DeviceCommand("audioVolume", "volumeUp")
            }
            "volume_down", "decrease_volume" -> {
                requireCapability("audioVolume")
                DeviceCommand("audioVolume", "volumeDown")
            }
            "mute" -> {
                val capability = requireAnyCapability("audioMute", "audioVolume")
                DeviceCommand(capability, "mute")
            }
            "unmute" -> {
                val capability = requireAnyCapability("audioMute", "audioVolume")
                DeviceCommand(capability, "unmute")
            }
            "toggle_mute" -> {
                val capability = requireAnyCapability("audioMute", "audioVolume")
                DeviceCommand(capability, if (currentMuteState(device) == "muted") "unmute" else "mute")
            }
            "channel_up" -> {
                requireCapability("tvChannel")
                DeviceCommand("tvChannel", "channelUp")
            }
            "channel_down" -> {
                requireCapability("tvChannel")
                DeviceCommand("tvChannel", "channelDown")
            }
            "channel", "set_channel", "tv_channel" -> {
                requireCapability("tvChannel")
                if (value.isBlank()) throw IllegalArgumentException("A TV channel number is required for '$action'.")
                DeviceCommand("tvChannel", "setTvChannel", JSONArray().put(value))
            }
            "channel_name", "set_channel_name" -> {
                requireCapability("tvChannel")
                if (value.isBlank()) throw IllegalArgumentException("A TV channel name is required for '$action'.")
                DeviceCommand("tvChannel", "setTvChannelName", JSONArray().put(value))
            }
            "input", "source", "set_input", "set_source", "input_source" -> {
                requireCapability("mediaInputSource")
                if (value.isBlank()) throw IllegalArgumentException("An input source is required, such as HDMI1, HDMI2, or TV.")
                DeviceCommand("mediaInputSource", "setInputSource", JSONArray().put(normalizeInputSource(value)))
            }
            "launch_app", "open_app", "tv_app" -> {
                if (value.isBlank()) throw IllegalArgumentException("An app name or app ID is required for '$action'.")
                val appId = when (normalizeName(value)) {
                    "netflix" -> "3201907018807"
                    "hbo", "hbo max" -> "3201601007230"
                    "prime", "prime video", "amazon prime" -> "3201910019365"
                    "youtube" -> "111299001912"
                    else -> value.trim()
                }
                when {
                    "custom.launchapp" in device.capabilities ->
                        DeviceCommand("custom.launchapp", "launchApp", JSONArray().put(appId))
                    "samsungvd.appControl" in device.capabilities ->
                        DeviceCommand(
                            "samsungvd.appControl",
                            "launch",
                            JSONArray().put(appId).put(JSONObject()).put(
                                JSONObject().put("requester", "").put("launchFailAction", "none")
                            )
                        )
                    else -> throw IllegalArgumentException(
                        "${device.displayName} does not support launching apps. " +
                            "Supported capabilities: ${device.capabilities.joinToString(", ").ifBlank { "none" }}."
                    )
                }
            }
            "up", "down", "left", "right", "home", "menu", "ok", "select", "enter", "back", "return", "exit",
            "remote_key", "tv_key", "key", "send_key" -> {
                val keyName = when (action) {
                    "up", "down", "left", "right", "home", "menu", "exit" -> action
                    "ok", "select", "enter" -> "ok"
                    "back", "return" -> "back"
                    else -> value
                }
                if (keyName.isBlank()) throw IllegalArgumentException("A remote key is required, such as up, down, ok, back, home, or menu.")
                buildRemoteKeyCommand(device, keyName)
            }
            "thermostat_mode", "set_thermostat_mode", "mode" -> {
                requireCapability("thermostatMode")
                if (value.isBlank()) throw IllegalArgumentException("A thermostat mode is required, such as heat, cool, auto, or off.")
                DeviceCommand("thermostatMode", "setThermostatMode", JSONArray().put(value))
            }
            "heat_setpoint", "set_heating_setpoint" -> {
                requireCapability("thermostatSetpoint")
                DeviceCommand("thermostatSetpoint", "setHeatingSetpoint", JSONArray().put(numericValue("temperature")))
            }
            "cool_setpoint", "set_cooling_setpoint" -> {
                requireCapability("thermostatSetpoint")
                DeviceCommand("thermostatSetpoint", "setCoolingSetpoint", JSONArray().put(numericValue("temperature")))
            }
            else -> throw IllegalArgumentException(
                "Unsupported SmartThings action '$action'. Use on, off, toggle, level, color_temperature, hue, " +
                    "saturation, set_color, lock, unlock, open, close, play, pause, stop, rewind, fast_forward, " +
                    "next, previous, volume, volume_up, volume_down, mute, unmute, toggle_mute, channel, channel_up, " +
                    "channel_down, input, launch_app, up, down, left, right, home, menu, ok, back, exit, " +
                    "thermostat_mode, heat_setpoint, or cool_setpoint."
            )
        }
    }

    private fun currentSwitchState(device: SmartHomeDevice): String? {
        return runCatching {
            val raw = requestJson("GET", "/devices/${device.id}/status")
            val components = raw.optJSONObject("components") ?: return null
            val names = components.keys()
            while (names.hasNext()) {
                val component = components.optJSONObject(names.next()) ?: continue
                val value = component.optJSONObject("switch")
                    ?.optJSONObject("switch")
                    ?.optString("value")
                    .orEmpty()
                if (value.isNotBlank()) return value
            }
            null
        }.getOrNull()
    }

    private fun currentMuteState(device: SmartHomeDevice): String? {
        return runCatching {
            val raw = requestJson("GET", "/devices/${device.id}/status")
            val components = raw.optJSONObject("components") ?: return null
            val names = components.keys()
            while (names.hasNext()) {
                val component = components.optJSONObject(names.next()) ?: continue
                val value = component.optJSONObject("audioMute")
                    ?.optJSONObject("mute")
                    ?.optString("value")
                    .orEmpty()
                if (value.isNotBlank()) return value
            }
            null
        }.getOrNull()
    }

    private fun buildRemoteKeyCommand(device: SmartHomeDevice, rawKey: String): DeviceCommand {
        val key = rawKey.trim().uppercase().replace('-', '_').replace(' ', '_')
        val samsungKey = when (key) {
            "OK", "ENTER", "SELECT", "CLICK" -> "OK"
            "BACK", "RETURN" -> "BACK"
            else -> key
        }
        if ("samsungvd.remoteControl" in device.capabilities) {
            return DeviceCommand(
                "samsungvd.remoteControl",
                "send",
                JSONArray().put(samsungKey).put("PRESS_AND_RELEASED")
            )
        }
        if ("keypadInput" in device.capabilities) {
            val keypadKey = if (samsungKey == "OK") "SELECT" else samsungKey
            return DeviceCommand("keypadInput", "sendKey", JSONArray().put(keypadKey))
        }
        throw IllegalArgumentException(
            "${device.displayName} does not support remote key commands. " +
                "Supported capabilities: ${device.capabilities.joinToString(", ").ifBlank { "none" }}."
        )
    }

    private fun normalizeInputSource(value: String): String {
        val clean = value.trim()
        val compact = clean.replace(Regex("\\s+"), "").lowercase()
        return when (compact) {
            "tv", "livetv", "digitaltv", "dtv" -> "digitalTv"
            "hdmi", "hdmi1" -> "HDMI1"
            "hdmi2" -> "HDMI2"
            "hdmi3" -> "HDMI3"
            "hdmi4" -> "HDMI4"
            "hdmi5" -> "HDMI5"
            "hdmi6" -> "HDMI6"
            "usb" -> "USB"
            "youtube" -> "YouTube"
            "aux" -> "aux"
            "bluetooth" -> "bluetooth"
            "optical" -> "optical"
            "wifi" -> "wifi"
            "network" -> "network"
            else -> clean
        }
    }

    private fun sendCommand(deviceId: String, command: DeviceCommand) {
        val payload = JSONObject().apply {
            put("commands", JSONArray().put(JSONObject().apply {
                put("component", command.component)
                put("capability", command.capability)
                put("command", command.command)
                put("arguments", command.arguments)
            }))
        }
        val response = requestJson("POST", "/devices/$deviceId/commands", payload)
        val results = response.optJSONArray("results") ?: return
        for (index in 0 until results.length()) {
            val result = results.optJSONObject(index) ?: continue
            val status = result.optString("status", "")
            val normalized = status.uppercase()
            if (normalized.contains("FAIL") || normalized.contains("ERROR") || normalized.contains("REJECT")) {
                val detail = result.optString("message", "").ifBlank { status.ifBlank { "unknown error" } }
                throw IllegalStateException(
                    "SmartThings rejected '${command.command}' (${command.capability}): $detail"
                )
            }
        }
    }

    private fun summarizeStatus(device: SmartHomeDevice, raw: JSONObject): String {
        val components = raw.optJSONObject("components")
            ?: return "${device.displayName}: no status reported."
        val parts = mutableListOf<String>()
        val componentNames = components.keys()
        while (componentNames.hasNext()) {
            val componentName = componentNames.next()
            val component = components.optJSONObject(componentName) ?: continue
            val capabilityNames = component.keys()
            while (capabilityNames.hasNext()) {
                val capabilityName = capabilityNames.next()
                val capability = component.optJSONObject(capabilityName) ?: continue
                val attributeNames = capability.keys()
                while (attributeNames.hasNext()) {
                    val attributeName = attributeNames.next()
                    val attribute = capability.optJSONObject(attributeName) ?: continue
                    if (!attribute.has("value")) continue
                    val value = attribute.opt("value")?.toString() ?: continue
                    val unit = attribute.optString("unit", "")
                    val label = if (componentName == "main") {
                        "$capabilityName.$attributeName"
                    } else {
                        "$componentName.$capabilityName.$attributeName"
                    }
                    parts.add("$label=$value${if (unit.isNotBlank()) " $unit" else ""}")
                }
            }
        }
        val location = if (device.room.isNotBlank()) " (${device.room})" else ""
        return "${device.displayName}$location: " +
            if (parts.isEmpty()) "no readable attributes." else parts.joinToString(", ") + "."
    }

    private fun fetchItems(path: String): List<JSONObject> {
        val items = mutableListOf<JSONObject>()
        var next: String? = path
        var pageCount = 0
        while (!next.isNullOrBlank() && pageCount < 20) {
            val json = requestJson("GET", next)
            val pageItems = json.optJSONArray("items") ?: JSONArray()
            for (index in 0 until pageItems.length()) {
                pageItems.optJSONObject(index)?.let(items::add)
            }
            next = json.optJSONObject("_links")
                ?.optJSONObject("next")
                ?.optString("href")
                ?.takeIf { it.isNotBlank() }
            pageCount++
        }
        return items
    }

    private fun requestJson(method: String, path: String, body: JSONObject? = null): JSONObject {
        val token = preferences.smartThingsToken
            .removePrefix("Bearer ")
            .removePrefix("bearer ")
            .trim()
        if (token.isBlank()) {
            throw IllegalStateException(
                "SmartThings is not connected. Add a SmartThings personal access token in Settings > Smart Home & SmartThings."
            )
        }

        val url = when {
            path.startsWith("http://") || path.startsWith("https://") -> path
            path.startsWith("/v1/") -> "https://api.smartthings.com$path"
            else -> BASE_URL + path
        }
        val requestBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")

        when (method) {
            "POST" -> requestBuilder.post((body?.toString() ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            "PUT" -> requestBuilder.put((body?.toString() ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            else -> requestBuilder.get()
        }

        client.newCall(requestBuilder.build()).execute().use { response ->
            val responseBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val errorMessage = runCatching {
                    val error = JSONObject(responseBody)
                    error.optString("message").ifBlank { error.optString("error").ifBlank { error.toString() } }
                }.getOrDefault(responseBody.ifBlank { response.message })
                throw IllegalStateException(authErrorMessage(response.code, errorMessage))
            }
            if (responseBody.isBlank()) return JSONObject()
            return JSONObject(responseBody)
        }
    }

    private fun authErrorMessage(code: Int, detail: String): String = when (code) {
        401 -> "SmartThings rejected the token (HTTP 401). Personal access tokens expire, so generate a new one at " +
            "account.smartthings.com/tokens and save it in Settings > Smart Home & SmartThings. Details: $detail"
        403 -> "SmartThings denied access (HTTP 403). Make sure the token includes the devices, scenes, and " +
            "locations/rooms read and write scopes. Details: $detail"
        429 -> "SmartThings is rate limiting requests (HTTP 429). Wait a moment and try again. Details: $detail"
        else -> "SmartThings HTTP $code: $detail"
    }
}

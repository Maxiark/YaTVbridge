package com.local.tvbridge

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class BridgeCommand(
    val slug: String,
    val name: String,
    val type: String, // "launch", "media", "volume", "home", "url"
    val target: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("slug", slug)
        put("name", name)
        put("type", type)
        put("target", target)
    }

    companion object {
        fun fromJson(obj: JSONObject): BridgeCommand = BridgeCommand(
            slug = obj.optString("slug").trim().lowercase(),
            name = obj.optString("name").trim(),
            type = obj.optString("type", "launch").trim().lowercase(),
            target = obj.optString("target").trim()
        )
    }
}

class CommandStore(context: Context) {
    private val prefs = context.getSharedPreferences("tvbridge_prefs", Context.MODE_PRIVATE)

    var port: Int
        get() = prefs.getInt("port", 8088)
        set(value) = prefs.edit().putInt("port", value.coerceIn(1024, 65535)).apply()

    var token: String
        get() = prefs.getString("token", "") ?: ""
        set(value) = prefs.edit().putString("token", value.trim()).apply()

    fun getCommands(): List<BridgeCommand> {
        val raw = prefs.getString("commands_json", null)
        if (raw == null) {
            val defaults = defaultCommands()
            saveCommands(defaults)
            return defaults
        }
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { BridgeCommand.fromJson(arr.getJSONObject(it)) }
        } catch (_: Exception) {
            defaultCommands()
        }
    }

    fun saveCommands(commands: List<BridgeCommand>) {
        val arr = JSONArray()
        commands.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("commands_json", arr.toString()).apply()
    }

    fun upsertCommand(cmd: BridgeCommand): List<BridgeCommand> {
        val cleanSlug = cmd.slug.lowercase().replace(Regex("[^a-z0-9_-]"), "")
        require(cleanSlug.isNotEmpty()) { "Slug не может быть пустым (только a-z, 0-9, -, _)" }
        val normalized = cmd.copy(slug = cleanSlug, name = cmd.name.ifBlank { cleanSlug })
        val list = getCommands().filterNot { it.slug == cleanSlug }.toMutableList()
        list.add(normalized)
        saveCommands(list)
        return list
    }

    fun deleteCommand(slug: String): List<BridgeCommand> {
        val list = getCommands().filterNot { it.slug == slug }
        saveCommands(list)
        return list
    }

    fun findBySlug(slug: String): BridgeCommand? =
        getCommands().firstOrNull { it.slug.equals(slug, ignoreCase = true) }

    private fun defaultCommands(): List<BridgeCommand> = listOf(
        BridgeCommand("kodi", "Открыть Kodi", "launch", "org.xbmc.kodi"),
        BridgeCommand("pause", "Пауза / Продолжить", "media", "play_pause"),
        BridgeCommand("vol_up", "Громче", "volume", "up"),
        BridgeCommand("vol_down", "Тише", "volume", "down"),
        BridgeCommand("mute", "Без звука", "volume", "mute"),
        BridgeCommand("home", "Главный экран", "home", "")
    )
}

package com.local.tvbridge

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject

class ActionExecutor(private val context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun execute(cmd: BridgeCommand): Pair<Boolean, String> = when (cmd.type) {
        "launch" -> launchPackage(cmd.target)
        "media" -> sendMediaKey(cmd.target)
        "volume" -> handleVolume(cmd.target)
        "home" -> goHome()
        "url" -> openUrl(cmd.target)
        else -> false to "Неизвестный тип команды: ${cmd.type}"
    }

    fun launchPackage(pkg: String): Pair<Boolean, String> {
        if (pkg.isBlank()) return false to "Не указан package name"
        val pm = context.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(pkg)
            ?: pm.getLaunchIntentForPackage(pkg)
            ?: return false to "Приложение не найдено: $pkg"

        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        )
        return try {
            mainHandler.post { context.startActivity(intent) }
            true to "Запущено: $pkg"
        } catch (e: Exception) {
            false to "Ошибка запуска $pkg: ${e.message}"
        }
    }

    fun sendMediaKey(key: String): Pair<Boolean, String> {
        val keyCode = when (key.lowercase()) {
            "play_pause", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "prev", "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> return false to "Неизвестная медиа-клавиша: $key"
        }
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val now = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        return true to "Отправлена медиа-клавиша: $key"
    }

    fun handleVolume(action: String, levelOverride: Int? = null): Pair<Boolean, String> {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        return when (action.lowercase()) {
            "up" -> {
                audio.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                true to "Громкость увеличена"
            }
            "down" -> {
                audio.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                true to "Громкость уменьшена"
            }
            "mute" -> {
                audio.adjustStreamVolume(stream, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                true to "Звук переключён (mute)"
            }
            else -> {
                val pct = levelOverride ?: action.removePrefix("set:").toIntOrNull()
                    ?: return false to "Неизвестное действие громкости: $action"
                val max = audio.getStreamMaxVolume(stream)
                val target = ((pct.coerceIn(0, 100) / 100.0) * max).toInt()
                audio.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
                true to "Громкость установлена на $pct%"
            }
        }
    }

    fun goHome(): Pair<Boolean, String> {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        mainHandler.post { context.startActivity(intent) }
        return true to "Переход на главный экран"
    }

    fun openUrl(url: String): Pair<Boolean, String> {
        if (url.isBlank()) return false to "Пустой URL"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            mainHandler.post { context.startActivity(intent) }
            true to "Открыт URL: $url"
        } catch (e: Exception) {
            false to "Не удалось открыть URL: ${e.message}"
        }
    }

    fun listInstalledApps(): JSONArray {
        val pm = context.packageManager
        val seen = mutableSetOf<String>()
        val items = mutableListOf<Pair<String, String>>()

        val intents = listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        )
        for (i in intents) {
            for (ri in pm.queryIntentActivities(i, 0)) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (seen.add(pkg)) {
                    val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg }
                    items.add(label to pkg)
                }
            }
        }
        items.sortBy { it.first.lowercase() }
        val arr = JSONArray()
        items.forEach { (label, pkg) ->
            arr.put(JSONObject().put("name", label).put("package", pkg))
        }
        return arr
    }
}

package com.local.tvbridge

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var statusView: TextView
    private lateinit var urlView: TextView
    private lateinit var permView: TextView
    private lateinit var toggleBtn: Button
    private lateinit var store: CommandStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = CommandStore(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#11151E"))
            setPadding(72, 64, 72, 64)
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = "TVBridge"
            textSize = 34f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }

        urlView = TextView(this).apply {
            textSize = 24f
            setTextColor(Color.parseColor("#60A5FA"))
            setPadding(0, 16, 0, 8)
        }

        statusView = TextView(this).apply {
            textSize = 18f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 4, 0, 4)
        }

        permView = TextView(this).apply {
            textSize = 18f
            setPadding(0, 4, 0, 32)
        }

        toggleBtn = makeButton("Перезапустить сервер") {
            if (BridgeService.isRunning) {
                stopService(Intent(this, BridgeService::class.java))
            } else {
                startForegroundService(Intent(this, BridgeService::class.java))
            }
            window.decorView.postDelayed({ refreshUi() }, 300)
        }

        val overlayBtn = makeButton("Разрешение: Поверх других окон") {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            try { startActivity(intent) } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }

        val batteryBtn = makeButton("Настройки приложения (фон / батарея)") {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        }

        root.addView(title)
        root.addView(urlView)
        root.addView(statusView)
        root.addView(permView)
        root.addView(toggleBtn)
        root.addView(overlayBtn)
        root.addView(batteryBtn)
        setContentView(root)

        if (!BridgeService.isRunning) {
            startForegroundService(Intent(this, BridgeService::class.java))
        }
        toggleBtn.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun refreshUi() {
        val ip = HttpBridgeServer.getLocalIpAddress()
        val running = BridgeService.isRunning
        val hasOverlay = Settings.canDrawOverlays(this)

        urlView.text = "Откройте в браузере: http://$ip:${store.port}"
        statusView.text = if (running) "Сервер: работает в фоне" else "Сервер: остановлен"
        toggleBtn.text = if (running) "Остановить сервер" else "Запустить сервер"

        if (hasOverlay) {
            permView.text = "Поверх других окон: РАЗРЕШЕНО (можно запускать приложения из фона)"
            permView.setTextColor(Color.parseColor("#34D399"))
        } else {
            permView.text = "Поверх других окон: НЕ ВЫДАНО — нажмите кнопку ниже"
            permView.setTextColor(Color.parseColor("#F87171"))
        }
    }

    private fun makeButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 18f
            isFocusable = true
            isFocusableInTouchMode = false
            setPadding(32, 22, 32, 22)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 12, 0, 12) }
            setOnClickListener { onClick() }
        }
    }
}

package com.home.rem.jarvis.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.home.rem.jarvis.bridge.AppBridge
import java.net.Inet4Address

class TvSetupActivity : Activity() {
    private val updates = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var pairingCode: TextView
    private val refresh = object : Runnable {
        override fun run() {
            val preferences = TvSetupState.preferences(this@TvSetupActivity)
            val addresses = localAddresses().joinToString(" or ").ifBlank { "Connect the TV to your home network." }
            val paired = if (preferences.contains("token")) "Phone paired." else ""
            status.text = "${TvSetupState.status} $paired\nTV IP  $addresses"
            val pairing = TvSetupState.currentPairing()
            pairingCode.text = pairing?.code?.chunked(7)?.joinToString(" ") ?: ""
            pairingCode.visibility = if (pairing == null) View.GONE else View.VISIBLE
            updates.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(44), dp(28), dp(44), dp(28))
            setBackgroundColor(Color.rgb(30, 32, 33))
        }
        setContentView(ScrollView(this).apply { addView(content) })
        content.addView(label("Jarvis TV Companion", 30, bold = true))
        content.addView(label("Open TV apps from your paired phone on the home network.", 17))
        status = label("", 17)
        content.addView(status)
        pairingCode = label("", 31, bold = true).apply {
            typeface = Typeface.MONOSPACE
            setTextColor(Color.rgb(169, 224, 202))
        }
        content.addView(pairingCode)
        content.addView(label("On the phone, open Jarvis → Settings → Installed TV apps and enter the code shown here.", 17))
        val pair = addButton(content, "Show pairing code") {
            TvSetupState.pairing = TvSetupState.Pairing(AppBridge.makeCode(), SystemClock.elapsedRealtime() + 300_000)
            TvSetupState.preferences(this).edit().putBoolean("enabled", true).apply()
            TvSetupState.start(this)
            refreshNow()
        }
        addButton(content, "Disable app control and unpair") {
            TvSetupState.preferences(this).edit().clear().apply()
            TvSetupState.pairing = null
            TvSetupState.status = "App control is off."
            stopService(Intent(this, TvAppService::class.java))
            refreshNow()
        }
        pair.requestFocus()
        if (TvSetupState.preferences(this).getBoolean("enabled", false)) TvSetupState.start(this)
    }

    override fun onResume() {
        super.onResume()
        TvSetupState.visible = true
        refreshNow()
    }

    override fun onPause() {
        TvSetupState.visible = false
        updates.removeCallbacks(refresh)
        super.onPause()
    }

    private fun refreshNow() {
        updates.removeCallbacks(refresh)
        refresh.run()
    }

    private fun label(text: String, size: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(Color.WHITE)
        setPadding(0, 0, 0, dp(12))
        if (bold) setTypeface(null, Typeface.BOLD)
    }

    private fun addButton(parent: LinearLayout, title: String, action: () -> Unit) = Button(this).apply {
        text = title
        isAllCaps = false
        setOnClickListener { action() }
        parent.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    @Suppress("DEPRECATION")
    private fun localAddresses(): List<String> {
        val manager = getSystemService(ConnectivityManager::class.java)
        return manager.allNetworks.flatMap { network ->
            val caps = manager.getNetworkCapabilities(network)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true &&
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) != true
            ) emptyList()
            else manager.getLinkProperties(network)?.linkAddresses.orEmpty().mapNotNull { link ->
                (link.address as? Inet4Address)?.hostAddress
            }
        }.distinct()
    }
}

package com.ravenscope.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var engine: SensingEngine
    private lateinit var server: LocalServer
    private lateinit var webView: WebView
    private lateinit var modeBtn: Button
    private lateinit var sensBtn: Button

    private var simMode = false
    private var sensIndex = 0

    private val sensModes = listOf(
        "Med" to StateConfig(stillEnter = 0.10, motionEnter = 0.28, activeEnter = 0.62),
        "High" to StateConfig(stillEnter = 0.06, motionEnter = 0.18, activeEnter = 0.45),
        "Low" to StateConfig(stillEnter = 0.16, motionEnter = 0.36, activeEnter = 0.72)
    )

    companion object {
        private const val REQ_WIFI_PERMS = 1001
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.parseColor("#060911")

        store = Store(applicationContext)
        engine = SensingEngine(AndroidWifiCapture(applicationContext), store)
        server = LocalServer(assets, engine, store)
        server.start()
        engine.start()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#060911"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val topBar = buildTopBar()
        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#060911"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
        }

        root.addView(topBar)
        root.addView(webView)
        setContentView(root)

        requestWifiPermissionsIfNeeded()
        webView.loadUrl("http://127.0.0.1:${server.port}/")
    }

    private fun buildTopBar(): LinearLayout {
        val padH = dp(10)
        val padV = dp(8)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
            setBackgroundColor(Color.parseColor("#0D1322"))
        }

        val title = TextView(this).apply {
            text = "RavenScope"
            setTextColor(Color.parseColor("#E6F1FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val calBtn = makeBarButton("Calibrate") {
            engine.recalibrate()
            Toast.makeText(this, "Recalibrating baseline (30s) — keep phone still", Toast.LENGTH_SHORT).show()
        }

        sensBtn = makeBarButton("Sens: Med") {
            sensIndex = (sensIndex + 1) % sensModes.size
            val (label, cfg) = sensModes[sensIndex]
            sensBtn.text = "Sens: $label"
            engine.setStateConfig(cfg)
            Toast.makeText(this, "Sensitivity set to $label", Toast.LENGTH_SHORT).show()
        }

        modeBtn = makeBarButton("Wi-Fi") {
            simMode = !simMode
            if (simMode) {
                modeBtn.text = "Sim"
                engine.setBackend(SimulateCapture())
                Toast.makeText(this, "Switched to Physics Simulator", Toast.LENGTH_SHORT).show()
            } else {
                modeBtn.text = "Wi-Fi"
                engine.setBackend(AndroidWifiCapture(applicationContext))
                requestWifiPermissionsIfNeeded()
                Toast.makeText(this, "Switched to Live Wi-Fi RSSI", Toast.LENGTH_SHORT).show()
            }
        }

        bar.addView(title)
        bar.addView(calBtn)
        bar.addView(makeSpacer())
        bar.addView(sensBtn)
        bar.addView(makeSpacer())
        bar.addView(modeBtn)
        return bar
    }

    private fun makeSpacer(): android.view.View = android.view.View(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(6), 1)
    }

    private fun makeBarButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor("#2FE3CF"))
            setBackgroundColor(Color.parseColor("#182238"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setOnClickListener { onClick() }
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun requestWifiPermissionsIfNeeded() {
        val needed = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_WIFI_PERMS)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_WIFI_PERMS && grantResults.any { it != PackageManager.PERMISSION_GRANTED }) {
            Toast.makeText(
                this,
                "Location / Nearby Wi-Fi permission is needed to read Wi-Fi RSSI",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onDestroy() {
        webView.destroy()
        engine.stop()
        server.stop()
        store.close()
        super.onDestroy()
    }
}

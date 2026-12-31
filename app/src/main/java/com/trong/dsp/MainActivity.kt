package com.trong.dsp

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView

class MainActivity : Activity() {
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0b0e14")

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        }
        startForegroundService(Intent(this, DspService::class.java))

        web = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0b0e14"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            webChromeClient = WebChromeClient()
            addJavascriptInterface(JsBridge(), "AndroidDSP")
            loadUrl("file:///android_asset/ui.html")
        }
        setContentView(web)
    }

    @Suppress("DEPRECATION")
    private fun openPicker() {
        val it = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(it, 202)
    }

    private fun getName(uri: Uri): String {
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) return c.getString(idx)
            }
        } catch (_: Exception) {}
        return uri.lastPathSegment ?: "Nhạc không tên"
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 202 && res == RESULT_OK && data != null) {
            val list = ArrayList<Pair<Uri, String>>()
            val clip = data.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) {
                    val u = clip.getItemAt(i).uri
                    try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                    list.add(u to getName(u))
                }
            } else data.data?.let { u ->
                try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                list.add(u to getName(u))
            }
            if (list.isNotEmpty()) DspService.setPlaylist(list)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { moveTaskToBack(true) }

    inner class JsBridge {
        @JavascriptInterface fun getState(): String = DspEngine.getStateJson()
        @JavascriptInterface fun setParam(k: String, v: String) { DspEngine.setParam(k, v) }
        @JavascriptInterface fun setIp(ip: String) { DspEngine.saveIp(applicationContext, ip) }
        @JavascriptInterface fun loadP(i: Int) { DspEngine.loadPreset(applicationContext, i) }
        @JavascriptInterface fun saveP(i: Int) { DspEngine.savePreset(applicationContext, i) }
        @JavascriptInterface fun pickFiles() { runOnUiThread { openPicker() } }
        @JavascriptInterface fun togPlay() { DspService.togglePlay() }
        @JavascriptInterface fun goTrk(d: Int) { DspService.stepTrack(d) }
        @JavascriptInterface fun seek(v: Int) { DspService.seekPermille(v) }
    }
}

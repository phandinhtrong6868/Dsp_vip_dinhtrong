package com.trong.dsp

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var web: WebView
    private val libMap = HashMap<Long, Pair<Uri, String>>()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0b0e14")

        reqPerms()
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

    private fun hasAudioPerm(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
                   else Manifest.permission.READ_EXTERNAL_STORAGE
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun reqPerms() {
        val perms = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED)
                perms.add(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (perms.isNotEmpty()) requestPermissions(perms.toTypedArray(), 101)
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        if (req == 101 && hasAudioPerm()) {
            web.post { web.evaluateJavascript("loadLib()", null) }
        }
    }

    private fun scanAudioJson(): String {
        val root = JSONObject()
        if (!hasAudioPerm()) {
            root.put("perm", 0)
            root.put("items", JSONArray())
            return root.toString()
        }
        val arr = JSONArray()
        val tempMap = HashMap<Long, Pair<Uri, String>>()
        val useBucket = Build.VERSION.SDK_INT >= 29
        val proj = if (useBucket) arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.BUCKET_DISPLAY_NAME
        ) else arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION
        )
        val sel = "${MediaStore.Audio.Media.DURATION} >= 10000"
        val sort = "${MediaStore.Audio.Media.DATE_ADDED} DESC"
        try {
            contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj, sel, null, sort)?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val iDisp = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val iTit = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val iArt = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val iDur = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val iDir = if (useBucket) c.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME) else -1
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val disp = if (iDisp >= 0) c.getString(iDisp) else null
                    val tit = if (iTit >= 0) c.getString(iTit) else null
                    val name = if (!disp.isNullOrBlank()) disp.substringBeforeLast('.') else (tit ?: "Nhạc #$id")
                    val artRaw = if (iArt >= 0) c.getString(iArt) else null
                    val art = if (artRaw.isNullOrBlank() || artRaw == "<unknown>") "" else artRaw
                    val dur = if (iDur >= 0) (c.getLong(iDur) / 1000L).toInt() else 0
                    val dir = if (iDir >= 0) (c.getString(iDir) ?: "Khác") else "Bộ nhớ máy"
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    tempMap[id] = uri to name
                    arr.put(JSONObject().apply {
                        put("id", id)
                        put("uri", uri.toString())
                        put("n", name)
                        put("a", art)
                        put("d", dir)
                        put("t", dur)
                    })
                }
            }
        } catch (_: Exception) {}
        synchronized(libMap) {
            libMap.clear()
            libMap.putAll(tempMap)
        }
        root.put("perm", 1)
        root.put("items", arr)
        return root.toString()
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
            if (list.isNotEmpty()) DspService.setPlaylist(list, 0)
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
        @JavascriptInterface fun scanLib(): String = scanAudioJson()
        @JavascriptInterface fun askAudioPerm() { runOnUiThread { reqPerms() } }
        @JavascriptInterface fun getCurUri(): String = DspService.currentUriStr
        @JavascriptInterface fun playIds(idsCsv: String, startIdx: Int) {
            if (idsCsv.isBlank()) return
            val list = ArrayList<Pair<Uri, String>>()
            synchronized(libMap) {
                for (tok in idsCsv.split(",")) {
                    val id = tok.toLongOrNull() ?: continue
                    libMap[id]?.let { list.add(it) }
                }
            }
            if (list.isNotEmpty()) DspService.setPlaylist(list, startIdx)
        }
    }
}

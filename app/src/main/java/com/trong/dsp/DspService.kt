package com.trong.dsp

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import org.json.JSONObject
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer

class DspService : Service() {
    companion object {
        private val plLock = Any()
        private val playlist = ArrayList<Pair<Uri, String>>()
        @Volatile var trackIdx = 0
        @Volatile var cmdLoadTrack = -1
        @Volatile var cmdSeekMs = -1L
        @Volatile var cmdPlay = false

        fun setPlaylist(list: List<Pair<Uri, String>>) {
            synchronized(plLock) { playlist.clear(); playlist.addAll(list) }
            if (list.isNotEmpty()) {
                DspEngine.testMode = 0
                trackIdx = 0; cmdPlay = true; cmdLoadTrack = 0
            }
        }
        fun togglePlay() {
            synchronized(plLock) { if (playlist.isEmpty()) return }
            cmdPlay = !cmdPlay
        }
        fun stepTrack(delta: Int) {
            synchronized(plLock) {
                if (playlist.isEmpty()) return
                trackIdx = (trackIdx + delta + playlist.size) % playlist.size
                DspEngine.testMode = 0; cmdPlay = true; cmdLoadTrack = trackIdx
            }
        }
        fun seekPermille(v: Int) {
            val tot = DspEngine.totSec
            if (tot > 0) cmdSeekMs = (tot.toLong() * 1000L * v.coerceIn(0, 1000)) / 1000L
        }
    }

    @Volatile private var running = true
    @Volatile private var activeSock: Socket? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var ctrlSock: DatagramSocket? = null
    private var pingSock: DatagramSocket? = null

    override fun onCreate() {
        super.onCreate()
        DspEngine.init(applicationContext)
        startNotif()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TrongDSP::Wake").apply { acquire() }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wm.createWifiLock(mode, "TrongDSP::Wifi").apply { acquire() }

        Thread { runAudioLoop() }.start()
        Thread { runPingLoop() }.start()
    }

    private fun startNotif() {
        val chId = "trong_dsp_ch"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(chId, "Trong DSP Audio", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, chId)
            .setContentTitle("Trong DSP đang chạy nền")
            .setContentText("Phát nhạc TCP siêu mượt sang ESP32-S3")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, n)
    }

    private fun runPingLoop() {
        pingSock = DatagramSocket().apply { soTimeout = 500 }
        val rxBuf = ByteArray(256)
        val pingBytes = "PING".toByteArray()
        while (running) {
            try {
                val addr = InetAddress.getByName(DspEngine.espIp)
                pingSock?.send(DatagramPacket(pingBytes, 4, addr, 8888))
                val rx = DatagramPacket(rxBuf, rxBuf.size)
                pingSock?.receive(rx)
                val o = JSONObject(String(rx.data, 0, rx.length))
                DspEngine.espOnline = true
                DspEngine.espBuf = o.optInt("buf", 0)
                DspEngine.espTemp = o.optString("t", "--")
                DspEngine.espHum = o.optString("h", "--")
            } catch (_: Exception) {
                DspEngine.espOnline = false
            }
            try { Thread.sleep(2000) } catch (_: Exception) {}
        }
    }

    private fun runAudioLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        ctrlSock = DatagramSocket()
        val inL = FloatArray(256); val inR = FloatArray(256)
        val pktBuf = ByteArray(1028)
        val txBuf = ByteArray(4096) // Gom 4 block = 4KB (~23ms) toi uu WiFi
        var txLen = 0
        var seq = 0
        var cachedIp = ""
        var tcpOut: OutputStream? = null

        fun sendClear() {
            try {
                val a = InetAddress.getByName(DspEngine.espIp)
                ctrlSock?.send(DatagramPacket("CLR!".toByteArray(), 4, a, 8888))
            } catch (_: Exception) {}
        }

        fun closeTcp(sendClr: Boolean) {
            txLen = 0
            try { tcpOut?.close() } catch (_: Exception) {}
            try { activeSock?.close() } catch (_: Exception) {}
            tcpOut = null; activeSock = null
            if (sendClr) sendClear()
        }

        fun ensureTcp(): OutputStream? {
            val ip = DspEngine.espIp
            if (ip != cachedIp) { closeTcp(false); cachedIp = ip }
            tcpOut?.let { return it }
            return try {
                val s = Socket()
                s.tcpNoDelay = true
                s.sendBufferSize = 16384
                s.connect(InetSocketAddress(ip, 8888), 1500)
                activeSock = s
                tcpOut = s.getOutputStream()
                tcpOut
            } catch (_: Exception) {
                closeTcp(false)
                null
            }
        }

        fun flushPartial() {
            if (txLen > 0) {
                try { tcpOut?.write(txBuf, 0, txLen) } catch (_: Exception) {}
                txLen = 0
            }
        }

        fun sendBlock() {
            DspEngine.processBlock(inL, inR, pktBuf, seq++)
            System.arraycopy(pktBuf, 4, txBuf, txLen, 1024)
            txLen += 1024
            if (txLen < txBuf.size) return
            txLen = 0
            val out = ensureTcp()
            if (out == null) {
                try { Thread.sleep(50) } catch (_: Exception) {}
                return
            }
            try {
                out.write(txBuf, 0, txBuf.size)
            } catch (_: Exception) {
                closeTcp(false)
                try { Thread.sleep(50) } catch (_: Exception) {}
            }
        }

        while (running) {
            // 1. Che do phat song Test (Sin / Pink Noise / Sweep)
            if (DspEngine.testMode > 0) {
                DspEngine.isPlaying = false
                closeTcp(false)
                while (running && DspEngine.testMode > 0) {
                    DspEngine.fillTestBlock(inL, inR)
                    sendBlock()
                }
                closeTcp(true); continue
            }

            // 2. Cho nguoi dung bam Phat hoac chon bai
            var manualSwitch = false
            val curItem = synchronized(plLock) {
                if (playlist.isEmpty()) null
                else {
                    if (cmdLoadTrack >= 0) {
                        trackIdx = cmdLoadTrack.coerceIn(0, playlist.lastIndex)
                        cmdLoadTrack = -1
                        manualSwitch = true
                    }
                    if (cmdPlay) playlist[trackIdx] to playlist.size else null
                }
            }
            if (curItem == null) {
                if (DspEngine.isPlaying) { DspEngine.isPlaying = false; closeTcp(true) }
                try { Thread.sleep(30) } catch (_: Exception) {}
                continue
            }
            if (manualSwitch) closeTcp(false)

            // 3. Giai ma truc tiep tu bo nho va day qua TCP co dieu tiet tu dong
            val (item, totalTrks) = curItem
            val (uri, name) = item
            DspEngine.trackName = "[${trackIdx + 1}/$totalTrks] $name"
            DspEngine.curSec = 0; DspEngine.totSec = 0; DspEngine.isPlaying = true

            var pfd: android.os.ParcelFileDescriptor? = null
            var ext: MediaExtractor? = null
            var codec: MediaCodec? = null
            var finishedNaturally = false

            try {
                pfd = contentResolver.openFileDescriptor(uri, "r") ?: throw Exception("Không mở được file")
                ext = MediaExtractor().apply { setDataSource(pfd.fileDescriptor) }
                var tIdx = -1; var fmt: MediaFormat? = null
                for (i in 0 until ext.trackCount) {
                    val f = ext.getTrackFormat(i)
                    val m = f.getString(MediaFormat.KEY_MIME) ?: ""
                    if (m.startsWith("audio/")) { tIdx = i; fmt = f; break }
                }
                if (tIdx < 0 || fmt == null) throw Exception("Không phải file âm thanh")
                ext.selectTrack(tIdx)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                var inSr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var inCh = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    DspEngine.totSec = (fmt.getLong(MediaFormat.KEY_DURATION) / 1_000_000L).toInt()
                }

                var blkIdx = 0; var prevL = 0f; var prevR = 0f; var phase = 0.0

                fun feedShorts(sb: ShortBuffer) {
                    val step = inSr.toDouble() / DspEngine.SR
                    while (sb.hasRemaining() && running && DspEngine.testMode == 0 && cmdLoadTrack < 0) {
                        while (!cmdPlay && running && DspEngine.testMode == 0 && cmdLoadTrack < 0 && cmdSeekMs < 0) {
                            if (DspEngine.isPlaying) { DspEngine.isPlaying = false; closeTcp(true) }
                            try { Thread.sleep(25) } catch (_: Exception) {}
                        }
                        if (!running || DspEngine.testMode != 0 || cmdLoadTrack >= 0 || cmdSeekMs >= 0) return
                        DspEngine.isPlaying = true

                        val cL = sb.get() / 32768f
                        val cR = if (inCh >= 2 && sb.hasRemaining()) {
                            val rVal = sb.get() / 32768f
                            for (k in 2 until inCh) if (sb.hasRemaining()) sb.get()
                            rVal
                        } else cL

                        while (phase < 1.0) {
                            val f = phase.toFloat()
                            inL[blkIdx] = prevL + (cL - prevL) * f
                            inR[blkIdx] = prevR + (cR - prevR) * f
                            blkIdx++
                            if (blkIdx == 256) { sendBlock(); blkIdx = 0 }
                            phase += step
                        }
                        phase -= 1.0; prevL = cL; prevR = cR
                    }
                }

                if (mime == "audio/raw") {
                    val raw = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)
                    while (running && DspEngine.testMode == 0 && cmdLoadTrack < 0) {
                        if (cmdSeekMs >= 0) {
                            ext.seekTo(cmdSeekMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                            cmdSeekMs = -1L; blkIdx = 0; closeTcp(false)
                        }
                        if (!cmdPlay) {
                            if (DspEngine.isPlaying) { DspEngine.isPlaying = false; closeTcp(true) }
                            try { Thread.sleep(25) } catch (_: Exception) {}
                            continue
                        }
                        raw.clear()
                        val sz = ext.readSampleData(raw, 0)
                        if (sz < 0) { finishedNaturally = true; break }
                        DspEngine.curSec = (ext.sampleTime / 1_000_000L).toInt().coerceAtLeast(0)
                        raw.limit(sz); raw.position(0)
                        feedShorts(raw.asShortBuffer())
                        ext.advance()
                    }
                } else {
                    codec = MediaCodec.createDecoderByType(mime)
                    codec.configure(fmt, null, null, 0)
                    codec.start()
                    val info = MediaCodec.BufferInfo()
                    var inEos = false; var outEos = false

                    while (!outEos && running && DspEngine.testMode == 0 && cmdLoadTrack < 0) {
                        if (cmdSeekMs >= 0) {
                            ext.seekTo(cmdSeekMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                            codec.flush(); inEos = false; cmdSeekMs = -1L
                            blkIdx = 0; closeTcp(false)
                        }
                        if (!cmdPlay) {
                            if (DspEngine.isPlaying) { DspEngine.isPlaying = false; closeTcp(true) }
                            try { Thread.sleep(25) } catch (_: Exception) {}
                            continue
                        }
                        if (!inEos) {
                            val inIdx = codec.dequeueInputBuffer(5000)
                            if (inIdx >= 0) {
                                val ib = codec.getInputBuffer(inIdx)!!
                                val sz = ext.readSampleData(ib, 0)
                                if (sz < 0) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inEos = true
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, sz, ext.sampleTime, 0)
                                    ext.advance()
                                }
                            }
                        }
                        val outIdx = codec.dequeueOutputBuffer(info, 5000)
                        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val of = codec.outputFormat
                            inSr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            inCh = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        } else if (outIdx >= 0) {
                            try {
                                if (info.size > 0) {
                                    DspEngine.curSec = (info.presentationTimeUs / 1_000_000L).toInt().coerceAtLeast(0)
                                    val ob = codec.getOutputBuffer(outIdx)
                                    if (ob != null) {
                                        ob.position(info.offset); ob.limit(info.offset + info.size)
                                        feedShorts(ob.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer())
                                    }
                                }
                                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    outEos = true; finishedNaturally = true
                                }
                            } finally {
                                codec.releaseOutputBuffer(outIdx, false)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                DspEngine.trackName = "Lỗi giải mã: ${e.message ?: "không rõ"}"
                cmdPlay = false
                closeTcp(true)
            } finally {
                try { codec?.stop(); codec?.release() } catch (_: Exception) {}
                try { ext?.release() } catch (_: Exception) {}
                try { pfd?.close() } catch (_: Exception) {}
            }

            if (finishedNaturally && running && DspEngine.testMode == 0 && cmdLoadTrack < 0) {
                synchronized(plLock) {
                    if (playlist.size > 1) trackIdx = (trackIdx + 1) % playlist.size
                    else { flushPartial(); closeTcp(false); cmdPlay = false; DspEngine.isPlaying = false }
                }
            }
        }
        closeTcp(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        running = false
        try { activeSock?.close(); ctrlSock?.close(); pingSock?.close() } catch (_: Exception) {}
        try { wakeLock?.release(); wifiLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }
}

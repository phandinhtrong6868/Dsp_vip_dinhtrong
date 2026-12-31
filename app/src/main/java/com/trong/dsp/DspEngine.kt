package com.trong.dsp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*
import kotlin.random.Random

class Biquad {
    var b0 = 1f; var b1 = 0f; var b2 = 0f; var a1 = 0f; var a2 = 0f
    var z1 = 0f; var z2 = 0f
    fun proc(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }
    fun set(o: Biquad) { b0 = o.b0; b1 = o.b1; b2 = o.b2; a1 = o.a1; a2 = o.a2 }
    fun rst() { z1 = 0f; z2 = 0f }
}

class DynComp {
    private var env = 0f
    private var gain = 1f
    fun proc(x: Float, amt: Float, thr: Float, atk: Float, rel: Float): Float {
        val ax = abs(x)
        env += (if (ax > env) atk else rel) * (ax - env)
        var tgt = 1f
        if (env > thr && amt > 0.01f) {
            tgt = (thr + (env - thr) / (1f + amt * 3.5f)) / env
        }
        gain += 0.008f * (tgt - gain)
        return x * gain * (1f + amt * 0.25f)
    }
}

class DspCfg(
    var mode: Int = 1, var vol: Int = 65, var mute: Int = 0, var loud: Int = 1,
    var width: Int = 100, var slope: Int = 24, var muteB: Int = 0, var muteM: Int = 0,
    var invM: Int = 0, var dlyL: Int = 0, var dlyR: Int = 0, var exc: Int = 35,
    var cmp: Int = 40, var sweet: Int = 1, var bx: Int = -15, var by: Int = 15,
    var pre: Int = 0, var bal: Int = 0, var gainB: Int = 0, var gainM: Int = -2,
    var subHz: Int = 45, var xoL: Int = 150, var xoH: Int = 150,
    var eq: IntArray = IntArray(15)
) {
    fun copy(): DspCfg = DspCfg(
        mode, vol, mute, loud, width, slope, muteB, muteM, invM, dlyL, dlyR,
        exc, cmp, sweet, bx, by, pre, bal, gainB, gainM, subHz, xoL, xoH, eq.copyOf()
    )
}

object DspEngine {
    const val SR = 44100.0
    const val DLY_MAX = 512
    const val DLY_MSK = DLY_MAX - 1
    val EQF = doubleArrayOf(31.0,50.0,80.0,125.0,200.0,315.0,500.0,800.0,1250.0,2000.0,3150.0,5000.0,8000.0,12500.0,16000.0)

    private val lock = Any()
    var cfg = defP(0)
    @Volatile var dirty = true
    @Volatile var testMode = 0
    @Volatile var testFreq = 150
    @Volatile var curP = 0
    @Volatile var clipped = false
    @Volatile var espIp = "192.168.1.21"
    @Volatile var espOnline = false
    @Volatile var espBuf = 0
    @Volatile var espTemp = "--"
    @Volatile var espHum = "--"
    @Volatile var trackName = "Chưa chọn bài"
    @Volatile var isPlaying = false
    @Volatile var curSec = 0
    @Volatile var totSec = 0

    // Bo loc chay trong luong Audio
    private val eqL = Array(15) { Biquad() }
    private val eqR = Array(15) { Biquad() }
    private val eqAct = BooleanArray(15)
    private val bsLoL = Biquad(); private val bsLoR = Biquad()
    private val bsMiL = Biquad(); private val bsMiR = Biquad()
    private val bsHiL = Biquad(); private val bsHiR = Biquad()
    private val sw1L = bqPeak(3200.0, -2.5, 1.6); private val sw1R = bqPeak(3200.0, -2.5, 1.6)
    private val sw2L = bqPeak(220.0, 1.5, 1.2);   private val sw2R = bqPeak(220.0, 1.5, 1.2)
    private val ldLoL = Biquad(); private val ldLoR = Biquad()
    private val ldHiL = Biquad(); private val ldHiR = Biquad()
    private val exLpL = bqLPF(110.0); private val exLpR = bqLPF(110.0)
    private val exHpL = bqHPF(75.0);  private val exHpR = bqHPF(75.0)
    private val exBpL = bqLPF(280.0); private val exBpR = bqLPF(280.0)
    private val subF = Biquad(); private val lp1 = Biquad(); private val lp2 = Biquad()
    private val hp1 = Biquad(); private val hp2 = Biquad()
    private val cmpB1 = DynComp(); private val cmpB2 = DynComp()
    private val cmpM1 = DynComp(); private val cmpM2 = DynComp()
    private val dlyBufL = FloatArray(DLY_MAX); private val dlyBufR = FloatArray(DLY_MAX)
    private var dIdx = 0; private var dSampL = 0; private var dSampR = 0
    private var spLoL = 0f; private var spLoR = 0f
    private var loc = defP(0); private var bsAct = false
    private var preG = 1f; private var mG = 0.42f; private var gB = 1f; private var gM = 1f
    private var bL = 1f; private var bR = 1f; private var wid = 1f
    private var excAmt = 0f; private var cmpAmt = 0f

    // Bien song test
    private var ph = 0.0; private var swF = 40.0
    private var pb0 = 0f; private var pb1 = 0f; private var pb2 = 0f
    private var pb3 = 0f; private var pb4 = 0f; private var pb5 = 0f; private var pb6 = 0f

    fun defP(idx: Int): DspCfg = when (idx) {
        0 -> DspCfg(mode=1, gainB=0, gainM=-2, loud=1, sweet=1, exc=35, cmp=40, bx=-15, by=15, subHz=45, xoL=150, xoH=150)
        1 -> DspCfg(mode=1, gainB=0, gainM=-1, loud=1, sweet=1, exc=25, cmp=35, bx=15, by=10, subHz=45, xoL=160, xoH=160)
        2 -> DspCfg(mode=1, gainB=2, gainM=-2, loud=1, sweet=0, exc=60, cmp=55, bx=-30, by=45, subHz=40, xoL=140, xoH=140)
        else -> DspCfg(mode=0, gainB=0, gainM=0, loud=0, sweet=0, exc=0, cmp=0, bx=0, by=0, subHz=20, xoL=150, xoH=150)
    }

    fun init(ctx: Context) {
        val sp = ctx.getSharedPreferences("dsp_app", Context.MODE_PRIVATE)
        espIp = sp.getString("ip", "192.168.1.21") ?: "192.168.1.21"
        loadPreset(ctx, sp.getInt("lp", 0))
    }

    fun saveIp(ctx: Context, ip: String) {
        if (ip.isBlank()) return
        espIp = ip.trim()
        ctx.getSharedPreferences("dsp_app", Context.MODE_PRIVATE).edit().putString("ip", espIp).apply()
    }

    fun savePreset(ctx: Context, idx: Int) {
        val p = idx.coerceIn(0, 3); curP = p
        val c = synchronized(lock) { cfg.copy() }
        val o = JSONObject().apply {
            put("mode", c.mode); put("vol", c.vol); put("loud", c.loud); put("sweet", c.sweet)
            put("exc", c.exc); put("cmp", c.cmp); put("bx", c.bx); put("by", c.by)
            put("pre", c.pre); put("wid", c.width); put("bal", c.bal); put("sub", c.subHz)
            put("xl", c.xoL); put("xh", c.xoH); put("slp", c.slope); put("gb", c.gainB)
            put("gm", c.gainM); put("invM", c.invM); put("dL", c.dlyL); put("dR", c.dlyR)
            val arr = JSONArray(); c.eq.forEach { arr.put(it) }; put("eq", arr)
        }
        ctx.getSharedPreferences("dsp_app", Context.MODE_PRIVATE).edit()
            .putString("p$p", o.toString()).putInt("lp", p).apply()
    }

    fun loadPreset(ctx: Context, idx: Int) {
        val p = idx.coerceIn(0, 3); curP = p
        val raw = ctx.getSharedPreferences("dsp_app", Context.MODE_PRIVATE).getString("p$p", null)
        val c = defP(p)
        if (raw != null) {
            try {
                val o = JSONObject(raw)
                c.mode = o.optInt("mode", c.mode); c.vol = o.optInt("vol", c.vol)
                c.loud = o.optInt("loud", c.loud); c.sweet = o.optInt("sweet", c.sweet)
                c.exc = o.optInt("exc", c.exc); c.cmp = o.optInt("cmp", c.cmp)
                c.bx = o.optInt("bx", c.bx); c.by = o.optInt("by", c.by)
                c.pre = o.optInt("pre", c.pre); c.width = o.optInt("wid", c.width)
                c.bal = o.optInt("bal", c.bal); c.subHz = o.optInt("sub", c.subHz)
                c.xoL = o.optInt("xl", c.xoL); c.xoH = o.optInt("xh", c.xoH)
                c.slope = o.optInt("slp", c.slope); c.gainB = o.optInt("gb", c.gainB)
                c.gainM = o.optInt("gm", c.gainM); c.invM = o.optInt("invM", c.invM)
                c.dlyL = o.optInt("dL", c.dlyL); c.dlyR = o.optInt("dR", c.dlyR)
                val arr = o.optJSONArray("eq")
                if (arr != null) for (i in 0 until min(15, arr.length())) c.eq[i] = arr.optInt(i, 0)
            } catch (_: Exception) {}
        }
        synchronized(lock) { cfg = c; dirty = true }
    }

    fun setParam(k: String, v: String) {
        if (k == "test") { testMode = (v.toIntOrNull() ?: 0).coerceIn(0, 3); return }
        if (k == "tfreq") { testFreq = (v.toIntOrNull() ?: 150).coerceIn(30, 10000); return }
        synchronized(lock) {
            val iv = v.toIntOrNull() ?: 0
            when {
                k == "mode" -> cfg.mode = if (iv != 0) 1 else 0
                k == "vol" -> cfg.vol = iv.coerceIn(0, 100)
                k == "mute" -> cfg.mute = if (iv != 0) 1 else 0
                k == "pre" -> cfg.pre = iv.coerceIn(-12, 6)
                k == "loud" -> cfg.loud = if (iv != 0) 1 else 0
                k == "sweet" -> cfg.sweet = if (iv != 0) 1 else 0
                k == "exc" -> cfg.exc = iv.coerceIn(0, 100)
                k == "cmp" -> cfg.cmp = iv.coerceIn(0, 100)
                k == "bx" -> cfg.bx = iv.coerceIn(-100, 100)
                k == "by" -> cfg.by = iv.coerceIn(-100, 100)
                k == "wid" -> cfg.width = iv.coerceIn(0, 160)
                k == "bal" -> cfg.bal = iv.coerceIn(-10, 10)
                k == "sub" -> cfg.subHz = iv.coerceIn(20, 80)
                k == "xl" -> cfg.xoL = iv.coerceIn(40, 4000)
                k == "xh" -> cfg.xoH = iv.coerceIn(40, 4000)
                k == "slp" -> cfg.slope = if (iv == 12) 12 else 24
                k == "gb" -> cfg.gainB = iv.coerceIn(-12, 6)
                k == "gm" -> cfg.gainM = iv.coerceIn(-12, 6)
                k == "muteB" -> cfg.muteB = if (iv != 0) 1 else 0
                k == "muteM" -> cfg.muteM = if (iv != 0) 1 else 0
                k == "invM" -> cfg.invM = if (iv != 0) 1 else 0
                k == "dL" -> cfg.dlyL = iv.coerceIn(0, 100)
                k == "dR" -> cfg.dlyR = iv.coerceIn(0, 100)
                k == "eqall" -> v.split(",").forEachIndexed { i, s -> if (i < 15) cfg.eq[i] = (s.toIntOrNull() ?: 0).coerceIn(-24, 24) }
                k.startsWith("eq") -> {
                    val idx = k.substring(2).toIntOrNull() ?: -1
                    if (idx in 0..14) cfg.eq[idx] = iv.coerceIn(-24, 24)
                }
            }
            dirty = true
        }
    }

    fun getStateJson(): String {
        val c = synchronized(lock) { cfg.copy() }
        val cl = clipped; clipped = false
        val o = JSONObject().apply {
            put("mode", c.mode); put("vol", c.vol); put("mute", c.mute); put("pre", c.pre)
            put("loud", c.loud); put("sweet", c.sweet); put("exc", c.exc); put("cmp", c.cmp)
            put("bx", c.bx); put("by", c.by); put("wid", c.width); put("bal", c.bal)
            val arr = JSONArray(); c.eq.forEach { arr.put(it) }; put("eq", arr)
            put("sub", c.subHz); put("xl", c.xoL); put("xh", c.xoH); put("slp", c.slope)
            put("gb", c.gainB); put("gm", c.gainM); put("muteB", c.muteB); put("muteM", c.muteM)
            put("invM", c.invM); put("dL", c.dlyL); put("dR", c.dlyR); put("test", testMode)
            put("tfreq", testFreq); put("p", curP); put("clip", if (cl) 1 else 0)
            put("ip", espIp); put("on", if (espOnline) 1 else 0); put("buf", espBuf)
            put("t", espTemp); put("h", espHum); put("trk", trackName)
            put("play", if (isPlaying) 1 else 0); put("cur", curSec); put("tot", totSec)
        }
        return o.toString()
    }

    private fun bqPeak(fc: Double, dB: Double, qv: Double): Biquad {
        val q = Biquad()
        if (abs(dB) < 0.05) return q
        val a = 10.0.pow(dB / 40.0); val w0 = 2.0 * PI * fc / SR
        val cw = cos(w0); val al = sin(w0) / (2.0 * qv); val a0 = 1.0 + al / a
        q.b0=((1+al*a)/a0).toFloat(); q.b1=((-2*cw)/a0).toFloat(); q.b2=((1-al*a)/a0).toFloat()
        q.a1=((-2*cw)/a0).toFloat(); q.a2=((1-al/a)/a0).toFloat()
        return q
    }
    private fun bqLS(fc: Double, dB: Double): Biquad {
        val q = Biquad(); if (abs(dB) < 0.05) return q
        val a = 10.0.pow(dB / 40.0); val w0 = 2.0 * PI * fc / SR
        val cw = cos(w0); val al = sin(w0) * 0.70710678; val bt = 2.0 * sqrt(a) * al
        val a0 = (a+1) + (a-1)*cw + bt
        q.b0=(a*((a+1)-(a-1)*cw+bt)/a0).toFloat(); q.b1=(2*a*((a-1)-(a+1)*cw)/a0).toFloat()
        q.b2=(a*((a+1)-(a-1)*cw-bt)/a0).toFloat(); q.a1=(-2*((a-1)+(a+1)*cw)/a0).toFloat()
        q.a2=(((a+1)+(a-1)*cw-bt)/a0).toFloat()
        return q
    }
    private fun bqHS(fc: Double, dB: Double): Biquad {
        val q = Biquad(); if (abs(dB) < 0.05) return q
        val a = 10.0.pow(dB / 40.0); val w0 = 2.0 * PI * fc / SR
        val cw = cos(w0); val al = sin(w0) * 0.70710678; val bt = 2.0 * sqrt(a) * al
        val a0 = (a+1) - (a-1)*cw + bt
        q.b0=(a*((a+1)+(a-1)*cw+bt)/a0).toFloat(); q.b1=(-2*a*((a-1)+(a+1)*cw)/a0).toFloat()
        q.b2=(a*((a+1)+(a-1)*cw-bt)/a0).toFloat(); q.a1=(2*((a-1)-(a+1)*cw)/a0).toFloat()
        q.a2=(((a+1)-(a-1)*cw-bt)/a0).toFloat()
        return q
    }
    private fun bqLPF(fc: Double): Biquad {
        val q = Biquad(); val w0 = 2.0 * PI * fc / SR; val cw = cos(w0); val al = sin(w0) / 1.41421356; val a0 = 1 + al
        q.b0=(((1-cw)*0.5)/a0).toFloat(); q.b1=((1-cw)/a0).toFloat(); q.b2=q.b0
        q.a1=((-2*cw)/a0).toFloat(); q.a2=((1-al)/a0).toFloat()
        return q
    }
    private fun bqHPF(fc: Double): Biquad {
        val q = Biquad(); val w0 = 2.0 * PI * fc / SR; val cw = cos(w0); val al = sin(w0) / 1.41421356; val a0 = 1 + al
        q.b0=(((1+cw)*0.5)/a0).toFloat(); q.b1=(-(1+cw)/a0).toFloat(); q.b2=q.b0
        q.a1=((-2*cw)/a0).toFloat(); q.a2=((1-al)/a0).toFloat()
        return q
    }
    private fun lim(x: Float): Float = when {
        x > 0.90f -> 0.90f + 0.10f * tanh(((x - 0.90f) * 10f).toDouble()).toFloat()
        x < -0.90f -> -0.90f + 0.10f * tanh(((x + 0.90f) * 10f).toDouble()).toFloat()
        else -> x
    }

    private fun refreshCoeffs() {
        loc = synchronized(lock) { dirty = false; cfg.copy() }
        for (i in 0 until 15) {
            eqAct[i] = loc.eq[i] != 0
            if (eqAct[i]) { val b = bqPeak(EQF[i], loc.eq[i] * 0.5, 2.15); eqL[i].set(b); eqR[i].set(b) }
            else { eqL[i].rst(); eqR[i].rst() }
        }
        bsAct = (loc.bx != 0 || loc.by != 0)
        if (bsAct) {
            val tx = loc.bx / 100.0; val ty = loc.by / 100.0
            val b1 = bqLS(220.0, -4.5 * tx + 4.5 * ty)
            val b2 = bqPeak(1100.0, -3.0 * ty, 0.9)
            val b3 = bqHS(3800.0, 4.5 * tx + 4.0 * ty)
            bsLoL.set(b1); bsLoR.set(b1); bsMiL.set(b2); bsMiR.set(b2); bsHiL.set(b3); bsHiR.set(b3)
        } else { bsLoL.rst(); bsLoR.rst(); bsMiL.rst(); bsMiR.rst(); bsHiL.rst(); bsHiR.rst() }

        if (loc.loud != 0) {
            var sc = 1.0 - loc.vol / 100.0; sc *= sc
            val bl = bqLS(75.0, 7.5 * sc); val bh = bqHS(9500.0, 4.5 * sc)
            ldLoL.set(bl); ldLoR.set(bl); ldHiL.set(bh); ldHiR.set(bh)
        } else { ldLoL.rst(); ldLoR.rst(); ldHiL.rst(); ldHiR.rst() }

        subF.set(bqHPF(loc.subHz.toDouble()))
        val lp = bqLPF(loc.xoL.toDouble()); lp1.set(lp); lp2.set(lp)
        val hp = bqHPF(loc.xoH.toDouble()); hp1.set(hp); hp2.set(hp)

        preG = 10.0.pow(loc.pre / 20.0).toFloat()
        mG = if (loc.mute != 0) 0f else ((loc.vol / 100f) * (loc.vol / 100f))
        gB = if (loc.muteB != 0) 0f else 10.0.pow(loc.gainB / 20.0).toFloat()
        gM = if (loc.muteM != 0) 0f else 10.0.pow(loc.gainM / 20.0).toFloat()
        if (loc.invM != 0) gM = -gM
        wid = loc.width / 100f
        bL = if (loc.bal > 0) 1f - loc.bal * 0.1f else 1f
        bR = if (loc.bal < 0) 1f + loc.bal * 0.1f else 1f
        excAmt = (loc.exc / 100f) * 0.55f
        cmpAmt = loc.cmp / 100f
        dSampL = (loc.dlyL * 0.1 * SR / 1000.0).toInt().coerceIn(0, DLY_MAX - 2)
        dSampR = (loc.dlyR * 0.1 * SR / 1000.0).toInt().coerceIn(0, DLY_MAX - 2)
    }

    fun fillTestBlock(inL: FloatArray, inR: FloatArray) {
        val tm = testMode; val tf = testFreq.toDouble()
        for (i in 0 until 256) {
            val s = when (tm) {
                1 -> { ph += 2.0 * PI * tf / SR; if (ph > 2.0 * PI) ph -= 2.0 * PI; (sin(ph) * 0.45).toFloat() }
                2 -> {
                    val w = Random.nextFloat() * 2f - 1f
                    pb0=0.99886f*pb0+w*0.0555179f; pb1=0.99332f*pb1+w*0.0750759f; pb2=0.96900f*pb2+w*0.1538520f
                    pb3=0.86650f*pb3+w*0.3104856f; pb4=0.55000f*pb4+w*0.5329522f; pb5=-0.7616f*pb5-w*0.0168980f
                    val out = (pb0+pb1+pb2+pb3+pb4+pb5+pb6+w*0.5362f)*0.09f; pb6=w*0.115926f; out
                }
                else -> {
                    swF *= 1.000013; if (swF > 4000.0) swF = 40.0
                    ph += 2.0 * PI * swF / SR; if (ph > 2.0 * PI) ph -= 2.0 * PI; (sin(ph) * 0.42).toFloat()
                }
            }
            inL[i] = s; inR[i] = s
        }
    }

    fun processBlock(inL: FloatArray, inR: FloatArray, pkt: ByteArray, seq: Int) {
        if (dirty) refreshCoeffs()
        pkt[0] = (seq and 0xFF).toByte(); pkt[1] = ((seq shr 8) and 0xFF).toByte()
        pkt[2] = ((seq shr 16) and 0xFF).toByte(); pkt[3] = ((seq shr 24) and 0xFF).toByte()

        var pos = 4
        for (i in 0 until 256) {
            var l = inL[i] * preG; var r = inR[i] * preG
            var oL: Float; var oR: Float
            if (loc.mode == 0) {
                for (b in 0 until 15) if (eqAct[b]) { l = eqL[b].proc(l); r = eqR[b].proc(r) }
                if (bsAct) { l = bsHiL.proc(bsMiL.proc(bsLoL.proc(l))); r = bsHiR.proc(bsMiR.proc(bsLoR.proc(r))) }
                if (loc.sweet != 0) { l = sw2L.proc(sw1L.proc(l)); r = sw2R.proc(sw1R.proc(r)) }
                if (loc.loud != 0) { l = ldHiL.proc(ldLoL.proc(l)); r = ldHiR.proc(ldLoR.proc(r)) }
                if (excAmt > 0.005f) {
                    val b1 = exLpL.proc(l) * 2.8f; val b2 = exLpR.proc(r) * 2.8f
                    l += exBpL.proc(exHpL.proc(tanh(b1.toDouble()).toFloat() + 0.35f * b1 * b1)) * excAmt
                    r += exBpR.proc(exHpR.proc(tanh(b2.toDouble()).toFloat() + 0.35f * b2 * b2)) * excAmt
                }
                if (cmpAmt > 0.01f) {
                    spLoL += 0.0281f * (l - spLoL); spLoR += 0.0281f * (r - spLoR)
                    l = cmpB1.proc(spLoL, cmpAmt, 0.28f, 0.0015f, 0.00014f) + cmpM1.proc(l - spLoL, cmpAmt, 0.35f, 0.0028f, 0.00021f)
                    r = cmpB2.proc(spLoR, cmpAmt, 0.28f, 0.0015f, 0.00014f) + cmpM2.proc(r - spLoR, cmpAmt, 0.35f, 0.0028f, 0.00021f)
                }
                val m = (l + r) * 0.5f; val s = (l - r) * 0.5f * wid
                oL = (m + s) * bL * mG; oR = (m - s) * bR * mG
            } else {
                var m = (l + r) * 0.5f
                for (b in 0 until 15) if (eqAct[b]) m = eqL[b].proc(m)
                if (bsAct) m = bsHiL.proc(bsMiL.proc(bsLoL.proc(m)))
                if (loc.sweet != 0) m = sw2L.proc(sw1L.proc(m))
                if (loc.loud != 0) m = ldHiL.proc(ldLoL.proc(m))
                if (excAmt > 0.005f) {
                    val b1 = exLpL.proc(m) * 2.8f
                    m += exBpL.proc(exHpL.proc(tanh(b1.toDouble()).toFloat() + 0.35f * b1 * b1)) * excAmt
                }
                var bs = if (loc.subHz > 20) subF.proc(m) else m
                bs = lp1.proc(bs); if (loc.slope == 24) bs = lp2.proc(bs)
                var md = hp1.proc(m); if (loc.slope == 24) md = hp2.proc(md)
                if (cmpAmt > 0.01f) {
                    bs = cmpB1.proc(bs, cmpAmt, 0.28f, 0.0015f, 0.00014f)
                    md = cmpM1.proc(md, cmpAmt, 0.35f, 0.0028f, 0.00021f)
                }
                oL = bs * gB * mG; oR = md * gM * mG
            }

            if (dSampL != 0 || dSampR != 0) {
                dlyBufL[dIdx] = oL; dlyBufR[dIdx] = oR
                oL = dlyBufL[(dIdx - dSampL) and DLY_MSK]
                oR = dlyBufR[(dIdx - dSampR) and DLY_MSK]
                dIdx = (dIdx + 1) and DLY_MSK
            }
            if (abs(oL) > 0.92f || abs(oR) > 0.92f) clipped = true
            val sL = (lim(oL) * 32767f).toInt().coerceIn(-32768, 32767)
            val sR = (lim(oR) * 32767f).toInt().coerceIn(-32768, 32767)
            pkt[pos++] = (sL and 0xFF).toByte(); pkt[pos++] = ((sL shr 8) and 0xFF).toByte()
            pkt[pos++] = (sR and 0xFF).toByte(); pkt[pos++] = ((sR shr 8) and 0xFF).toByte()
        }
    }
}

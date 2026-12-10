package com.vchu.musichaptics

/**
 * High-speed reflection bridge to Xiaomi MIUI's native RichTap engine:
 *   android.os.DynamicEffect.create(String heJson)
 *   android.os.HapticPlayer(DynamicEffect)
 * Pre-compiles DynamicEffect objects before playback for < 1ms trigger latency
 * (the same instant responsiveness as RichTapBounce and RichTapDynamics).
 */
object RichTapBridge {
    @Volatile private var activePlayer: Any? = null

    private val dynamicEffectClass: Class<*>? by lazy {
        try { Class.forName("android.os.DynamicEffect") } catch (_: Throwable) { null }
    }

    private val hapticPlayerClass: Class<*>? by lazy {
        try { Class.forName("android.os.HapticPlayer") } catch (_: Throwable) { null }
    }

    private val createMethod by lazy {
        try { dynamicEffectClass?.getMethod("create", String::class.java) } catch (_: Throwable) { null }
    }

    private val playerCtor by lazy {
        val de = dynamicEffectClass ?: return@lazy null
        try { hapticPlayerClass?.getConstructor(de) } catch (_: Throwable) { null }
    }

    private val start4 by lazy {
        try {
            hapticPlayerClass?.getMethod(
                "start",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
        } catch (_: Throwable) { null }
    }

    private val start3 by lazy {
        try {
            hapticPlayerClass?.getMethod(
                "start",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
        } catch (_: Throwable) { null }
    }

    private val start1 by lazy {
        try { hapticPlayerClass?.getMethod("start", Int::class.javaPrimitiveType) } catch (_: Throwable) { null }
    }

    private val start0 by lazy {
        try { hapticPlayerClass?.getMethod("start") } catch (_: Throwable) { null }
    }

    private val stopMethod by lazy {
        try { hapticPlayerClass?.getMethod("stop") } catch (_: Throwable) { null }
    }

    private val updateAmpMethod by lazy {
        try { hapticPlayerClass?.getMethod("updateAmplitude", Int::class.javaPrimitiveType) } catch (_: Throwable) { null }
    }

    fun engineInfo(): String {
        val rtve = try {
            val c = Class.forName("android.os.RichTapVibrationEffect")
            val code = c.getMethod("checkIfRichTapSupport").invoke(null)
            "RichTapVE=$code"
        } catch (_: Throwable) {
            "RichTapVE=none"
        }
        val mode = when {
            start3 != null -> "start3(1,0,amp)"
            start4 != null -> "start4(1,0,amp,0)"
            else -> "fallback"
        }
        return "$rtve | $mode"
    }

    fun isSupported(): Boolean {
        val hp = hapticPlayerClass ?: return false
        if (dynamicEffectClass == null) return false
        return try {
            (hp.getMethod("isAvailable").invoke(null) as? Boolean) ?: true
        } catch (_: Throwable) {
            true
        }
    }

    /** Pre-compile HE JSON into a native DynamicEffect object during analysis (zero playback lag). */
    fun compileEffect(heJson: String): Any? {
        return try {
            createMethod?.invoke(null, heJson)
        } catch (_: Throwable) {
            null
        }
    }

    fun playCompiled(effect: Any, amplitudeScale: Int = 255): String? {
        val ctor = playerCtor ?: return "HapticPlayer constructor not found"
        return try {
            stop()
            val player = ctor.newInstance(effect)
            activePlayer = player
            val amp = amplitudeScale.coerceIn(1, 255)
            // Match RichTapAudioPlayer: when freq == 0, call 3-arg start(loop, interval, amplitude)
            // so per-event Frequencies (30/45/50/100) are preserved instead of overridden by freq=0
            when {
                start3 != null -> start3!!.invoke(player, 1, 0, amp)
                start4 != null -> start4!!.invoke(player, 1, 0, amp, 0)
                start1 != null -> start1!!.invoke(player, 1)
                start0 != null -> start0!!.invoke(player)
                else -> return "No HapticPlayer.start method"
            }
            null
        } catch (t: Throwable) {
            (t.cause ?: t).toString()
        }
    }

    fun playHeJson(heJson: String, amplitudeScale: Int = 255): String? {
        val eff = compileEffect(heJson) ?: return "DynamicEffect.create returned null"
        return playCompiled(eff, amplitudeScale)
    }

    /** Live amplitude update while playing (like RichTapDynamics slider). */
    fun updateLiveAmplitude(amplitudeScale: Int) {
        val p = activePlayer ?: return
        try {
            updateAmpMethod?.invoke(p, amplitudeScale.coerceIn(1, 255))
        } catch (_: Throwable) {}
    }

    fun stop() {
        val p = activePlayer ?: return
        activePlayer = null
        try {
            stopMethod?.invoke(p)
        } catch (_: Throwable) {}
    }

    fun demoHeJson(): String {
        return """{"Metadata":{"Version":1,"Created":"2026-01-01","Description":"Demo"},"Pattern":[""" +
            """{"Event":{"Type":"transient","RelativeTime":0,"Parameters":{"Intensity":95,"Frequency":22}}},""" +
            """{"Event":{"Type":"transient","RelativeTime":240,"Parameters":{"Intensity":72,"Frequency":56}}},""" +
            """{"Event":{"Type":"transient","RelativeTime":460,"Parameters":{"Intensity":95,"Frequency":22}}},""" +
            """{"Event":{"Type":"continuous","RelativeTime":650,"Duration":550,"Parameters":{"Intensity":82,"Frequency":30,"Curve":[""" +
            """{"Time":0,"Intensity":0.0,"Frequency":0},""" +
            """{"Time":180,"Intensity":0.95,"Frequency":12},""" +
            """{"Time":400,"Intensity":0.7,"Frequency":-8},""" +
            """{"Time":550,"Intensity":0.0,"Frequency":0}]}}}]}"""
    }
}

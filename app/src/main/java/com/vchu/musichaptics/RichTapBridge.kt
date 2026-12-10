package com.vchu.musichaptics

/**
 * Reflection bridge to Xiaomi MIUI's built-in RichTap / MiHaptic engine:
 *   android.os.DynamicEffect.create(String heJson)
 *   android.os.HapticPlayer(DynamicEffect)
 * Zero root, zero Shizuku, zero external AAR required.
 */
object RichTapBridge {
    private var activePlayer: Any? = null

    private val dynamicEffectClass: Class<*>? by lazy {
        try { Class.forName("android.os.DynamicEffect") } catch (_: Throwable) { null }
    }

    private val hapticPlayerClass: Class<*>? by lazy {
        try { Class.forName("android.os.HapticPlayer") } catch (_: Throwable) { null }
    }

    fun isSupported(): Boolean {
        val hp = hapticPlayerClass ?: return false
        if (dynamicEffectClass == null) return false
        return try {
            val m = hp.getMethod("isAvailable")
            (m.invoke(null) as? Boolean) ?: true
        } catch (_: Throwable) {
            true
        }
    }

    fun playHeJson(heJson: String, amplitudeScale: Int = 255): String? {
        val deClass = dynamicEffectClass ?: return "DynamicEffect class not found"
        val hpClass = hapticPlayerClass ?: return "HapticPlayer class not found"
        return try {
            stop()
            val createMethod = deClass.getMethod("create", String::class.java)
            val effect = createMethod.invoke(null, heJson) ?: return "DynamicEffect.create returned null"
            val ctor = hpClass.getConstructor(deClass)
            val player = ctor.newInstance(effect)
            activePlayer = player

            val amp = amplitudeScale.coerceIn(1, 255)
            val started = try {
                hpClass.getMethod("start", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                    .invoke(player, 1, 0, amp, 0)
                true
            } catch (_: Throwable) {
                try {
                    hpClass.getMethod("start", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                        .invoke(player, 1, 0, amp)
                    true
                } catch (_: Throwable) {
                    try {
                        hpClass.getMethod("start", Int::class.javaPrimitiveType)
                            .invoke(player, 1)
                        true
                    } catch (_: Throwable) {
                        hpClass.getMethod("start").invoke(player)
                        true
                    }
                }
            }
            if (started) null else "Failed to start HapticPlayer"
        } catch (t: Throwable) {
            (t.cause ?: t).toString()
        }
    }

    fun stop() {
        val p = activePlayer ?: return
        activePlayer = null
        try {
            p.javaClass.getMethod("stop").invoke(p)
        } catch (_: Throwable) {}
    }

    fun demoHeJson(): String {
        return """{"Metadata":{"Version":1,"Created":"2026-01-01","Description":"Demo"},"Pattern":[""" +
            """{"Event":{"Type":"transient","RelativeTime":0,"Parameters":{"Intensity":95,"Frequency":25}}},""" +
            """{"Event":{"Type":"transient","RelativeTime":240,"Parameters":{"Intensity":75,"Frequency":58}}},""" +
            """{"Event":{"Type":"transient","RelativeTime":460,"Parameters":{"Intensity":95,"Frequency":25}}},""" +
            """{"Event":{"Type":"continuous","RelativeTime":650,"Duration":550,"Parameters":{"Intensity":80,"Frequency":32,"Curve":[""" +
            """{"Time":0,"Intensity":0.0,"Frequency":0},""" +
            """{"Time":180,"Intensity":0.9,"Frequency":15},""" +
            """{"Time":400,"Intensity":0.7,"Frequency":-10},""" +
            """{"Time":550,"Intensity":0.0,"Frequency":0}]}}}]}"""
    }
}

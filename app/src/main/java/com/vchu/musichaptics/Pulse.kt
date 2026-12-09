package com.vchu.musichaptics

import android.content.Context
import android.os.*

object Pulse {
    private fun vib(c: Context) =
        (c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator

    /** One crisp hit. scale 0..1. Uses the motor driver's tuned primitives, not raw on/off buzzing. */
    fun fire(c: Context, scale: Float) {
        val v = vib(c)
        val s = scale.coerceIn(0.15f, 1f)
        val prim = if (s > 0.75f) VibrationEffect.Composition.PRIMITIVE_THUD else VibrationEffect.Composition.PRIMITIVE_CLICK
        val e = if (v.areAllPrimitivesSupported(prim))
            VibrationEffect.startComposition().addPrimitive(prim, s).compose()
        else VibrationEffect.createOneShot(25, (s * 255).toInt().coerceIn(1, 255))
        try { v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM)) } catch (_: Throwable) {}
    }

    fun cancel(c: Context) = vib(c).cancel()
}

object Status {
    @Volatile var running = false
    @Volatile var hits = 0
    @Volatile var level = 0f
    @Volatile var msg = "Stopped"
}

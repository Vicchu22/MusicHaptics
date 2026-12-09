package com.vchu.musichaptics

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

class HapticPlayer(context: Context) {
    private val vibrator: Vibrator =
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator

    private val touchAttrs = VibrationAttributes.Builder()
        .setUsage(VibrationAttributes.USAGE_TOUCH)
        .build()

    val hasThud = vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_THUD)
    val hasClick = vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)
    val hasLowTick = vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
    val hasAmplitude = vibrator.hasAmplitudeControl()

    fun fire(kind: HapticKind, strength: Float, masterGain: Float) {
        val s = (strength * masterGain).coerceIn(0.15f, 1.0f)
        val effect = when (kind) {
            HapticKind.THUD -> {
                if (hasThud) {
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, s)
                        .compose()
                } else {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                }
            }
            HapticKind.HEAVY -> {
                if (hasClick) {
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, s)
                        .compose()
                } else {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                }
            }
            HapticKind.CLICK -> {
                if (hasClick) {
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, (s * 0.75f).coerceIn(0.15f, 1.0f))
                        .compose()
                } else {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                }
            }
            HapticKind.TICK -> {
                if (hasLowTick) {
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, (s * 0.7f).coerceIn(0.15f, 1.0f))
                        .compose()
                } else {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                }
            }
            HapticKind.BASS_BUZZ -> {
                val amp = if (hasAmplitude) (s * 210f).toInt().coerceIn(30, 255) else VibrationEffect.DEFAULT_AMPLITUDE
                VibrationEffect.createOneShot(42L, amp)
            }
        }
        try {
            vibrator.vibrate(effect, touchAttrs)
        } catch (_: Throwable) {
        }
    }

    fun cancel() {
        try { vibrator.cancel() } catch (_: Throwable) {}
    }
}

package com.vchu.musichaptics

import android.content.Context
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

    val hasPreHeavy = vibrator.areEffectsSupported(VibrationEffect.EFFECT_HEAVY_CLICK)[0] == Vibrator.VIBRATION_EFFECT_SUPPORT_YES
    val hasPreClick = vibrator.areEffectsSupported(VibrationEffect.EFFECT_CLICK)[0] == Vibrator.VIBRATION_EFFECT_SUPPORT_YES
    val hasPreTick = vibrator.areEffectsSupported(VibrationEffect.EFFECT_TICK)[0] == Vibrator.VIBRATION_EFFECT_SUPPORT_YES
    val hasAmplitude = vibrator.hasAmplitudeControl()

    fun fire(kind: HapticKind, strength: Float, masterGain: Float) {
        val s = (strength * masterGain).coerceIn(0.15f, 1.0f)
        val effect = when (kind) {
            HapticKind.THUD -> {
                if (hasPreHeavy) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                } else {
                    VibrationEffect.createOneShot(28L, (s * 255f).toInt().coerceIn(80, 255))
                }
            }
            HapticKind.HEAVY -> {
                if (hasPreHeavy && s > 0.7f) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                } else if (hasPreClick) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                } else {
                    VibrationEffect.createOneShot(22L, (s * 230f).toInt().coerceIn(60, 255))
                }
            }
            HapticKind.CLICK -> {
                if (hasPreClick) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                } else {
                    VibrationEffect.createOneShot(16L, (s * 190f).toInt().coerceIn(45, 255))
                }
            }
            HapticKind.TICK -> {
                if (hasPreTick) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                } else {
                    VibrationEffect.createOneShot(10L, (s * 140f).toInt().coerceIn(30, 255))
                }
            }
            HapticKind.BASS_BUZZ -> {
                val amp = if (hasAmplitude) (s * 210f).toInt().coerceIn(35, 255) else VibrationEffect.DEFAULT_AMPLITUDE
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

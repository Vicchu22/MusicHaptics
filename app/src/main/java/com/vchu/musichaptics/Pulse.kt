package com.vchu.musichaptics

import android.content.Context
import android.os.*

object Pulse {
    fun vib(c: Context) = (c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
    private val attrs by lazy { VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM) }
    fun play(c: Context, e: VibrationEffect) { try { vib(c).vibrate(e, attrs) } catch (_: Throwable) {} }
    fun cancel(c: Context) = vib(c).cancel()
    fun effectOk(c: Context, id: Int) = vib(c).areEffectsSupported(id)[0] == Vibrator.VIBRATION_EFFECT_SUPPORT_YES
    fun primOk(c: Context, id: Int) = vib(c).areAllPrimitivesSupported(id)
}

/** Effects per [band 0=bass,1=snare/mid,2=hats/high][tier 1=light,2=medium,3=hard]. Uses the motor driver's built-in tuned effects. */
class EffectSet(c: Context, style: Int) {
    private val t: Array<Array<VibrationEffect>>
    fun get(band: Int, tier: Int) = t[band][tier]

    init {
        fun shot(ms: Int, amp: Int) = VibrationEffect.createOneShot(ms.toLong(), amp)
        fun pre(id: Int, fb: VibrationEffect) = if (Pulse.effectOk(c, id)) VibrationEffect.createPredefined(id) else fb
        val tick = pre(VibrationEffect.EFFECT_TICK, shot(12, 200))
        val click = pre(VibrationEffect.EFFECT_CLICK, shot(20, 255))
        val heavy = pre(VibrationEffect.EFFECT_HEAVY_CLICK, shot(30, 255))
        val thud = if (Pulse.primOk(c, VibrationEffect.Composition.PRIMITIVE_THUD))
            VibrationEffect.startComposition().addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 1f).compose() else heavy
        fun spring(f: Float) = VibrationEffect.createWaveform(
            longArrayOf(0, 25, 35, 18, 35, 12),
            intArrayOf(0, (255 * f).toInt(), 0, (150 * f).toInt(), 0, (80 * f).toInt()), -1)
        t = when (style) {
            1 -> arrayOf(arrayOf(tick, tick, tick, click), arrayOf(tick, tick, tick, tick), arrayOf(tick, tick, tick, tick))      // soft
            2 -> arrayOf(arrayOf(click, spring(.45f), spring(.75f), spring(1f)), arrayOf(tick, tick, click, click), arrayOf(tick, tick, tick, tick)) // springy
            3 -> arrayOf(arrayOf(shot(40, 90), shot(40, 90), shot(40, 170), shot(45, 255)), arrayOf(shot(18, 70), shot(18, 70), shot(18, 90), shot(18, 90)), arrayOf(shot(12, 50), shot(12, 50), shot(12, 50), shot(12, 50))) // buzzy
            else -> arrayOf(arrayOf(click, click, heavy, thud), arrayOf(tick, tick, click, click), arrayOf(tick, tick, tick, tick)) // punchy
        }
    }
}

object Status {
    @Volatile var running = false
    @Volatile var hitsL = 0
    @Volatile var hitsM = 0
    @Volatile var hitsH = 0
    @Volatile var level = 0f
    @Volatile var msg = "Stopped"
}

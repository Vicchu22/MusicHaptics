package com.vchu.musichaptics

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Generates a 48 kHz haptic-A sample stream in real time from mono audio:
 * - Detects sharp bass/snare onsets (spectral energy jumps) and triggers a crisp 170 Hz resonant X-axis burst
 * - Optionally mixes a gated low-pass bass curve (45-130 Hz) for warm low-end texture
 */
class HapticDsp(
    var mode: Int = 0,          // 0 = Punch + Bass, 1 = Crisp Beats Only, 2 = Smooth Bass, 3 = Pass-through Ch3
    var strengthPct: Int = 85,  // 20..150
    var sensitivityPct: Int = 55 // 0..100
) {
    private val sr = 48000.0
    private fun coeff(hz: Double) = (1.0 - exp(-2.0 * PI * hz / sr)).toFloat()

    private val aSub = coeff(125.0)
    private val aMid = coeff(850.0)

    private var l1 = 0f; private var l2 = 0f
    private var m1 = 0f; private var m2 = 0f

    // 10ms energy tracking for onset detection
    private var winSumL = 0f
    private var winSumM = 0f
    private var winCount = 0
    private var avgL = 0.005f
    private var avgM = 0.005f
    private var prevL = 0f
    private var prevM = 0f
    private var cooldownSamples = 0

    // Resonant 170 Hz damped burst state (for X-axis punch)
    private var burstAmp = 0f
    private var burstPhase = 0.0
    private val burstPhaseInc = 2.0 * PI * 170.0 / sr
    private val burstDecay = exp(-1.0 / (0.014 * sr)).toFloat() // ~14ms crisp decay

    fun reset() {
        l1 = 0f; l2 = 0f; m1 = 0f; m2 = 0f
        winSumL = 0f; winSumM = 0f; winCount = 0
        avgL = 0.005f; avgM = 0.005f; prevL = 0f; prevM = 0f
        cooldownSamples = 0; burstAmp = 0f; burstPhase = 0.0
    }

    fun processSample(mono: Float, ch3PassThrough: Float): Short {
        if (mode == 3) {
            val scaled = (ch3PassThrough * (strengthPct / 100f)).coerceIn(-1f, 1f)
            return (scaled * 32767f).toInt().toShort()
        }

        l1 += aSub * (mono - l1); l2 += aSub * (l1 - l2)
        m1 += aMid * (mono - m1); m2 += aMid * (m1 - m2)

        val lo = l2
        val mid = m2 - l2

        winSumL += lo * lo
        winSumM += mid * mid
        winCount++

        if (cooldownSamples > 0) cooldownSamples--

        // Every 10ms (480 samples at 48kHz), check for a sharp beat onset
        if (winCount >= 480) {
            val eL = sqrt(winSumL / winCount)
            val eM = sqrt(winSumM / winCount)
            winSumL = 0f; winSumM = 0f; winCount = 0

            val thresh = 2.1f - 1.0f * (sensitivityPct / 100f) // 2.1 .. 1.1
            val bassJump = (eL > 0.012f) && (eL > avgL * thresh) && (eL > prevL * 1.18f)
            val midJump = (mode != 2) && (eM > 0.010f) && (eM > avgM * thresh * 1.15f) && (eM > prevM * 1.22f)

            if (cooldownSamples == 0 && (bassJump || midJump)) {
                val ratio = if (bassJump) eL / max(avgL, 1e-4f) else (eM / max(avgM, 1e-4f)) * 0.7f
                burstAmp = (ratio / (thresh * 1.6f)).coerceIn(0.4f, 1.0f)
                cooldownSamples = 4800 // min 100ms between punches so motor stays crisp
            }

            // Fast attack / slower release adaptive baseline
            avgL = if (eL > avgL) avgL * 0.85f + eL * 0.15f else avgL * 0.96f + eL * 0.04f
            avgM = if (eM > avgM) avgM * 0.85f + eM * 0.15f else avgM * 0.96f + eM * 0.04f
            prevL = eL; prevM = eM
        }

        // Synthesize resonant 170 Hz burst
        val punch = if (burstAmp > 0.005f) {
            val v = (sin(burstPhase).toFloat() * burstAmp)
            burstPhase += burstPhaseInc
            if (burstPhase > 2.0 * PI) burstPhase -= 2.0 * PI
            burstAmp *= burstDecay
            v
        } else {
            burstAmp = 0f
            0f
        }

        // Gated low-pass bass curve (only when bass is strong enough, keeping song sparse & clean)
        val bassGate = if (lo * lo > (avgL * avgL * 1.4f)) lo * 1.8f else 0f

        val rawOut = when (mode) {
            1 -> punch                                   // Crisp Beats Only
            2 -> bassGate.coerceIn(-0.9f, 0.9f)          // Smooth Bass Only
            else -> (punch * 0.85f + bassGate * 0.45f)   // Punch + Bass Curve
        }

        val finalSample = (rawOut * (strengthPct / 100f)).coerceIn(-1f, 1f)
        return (finalSample * 32767f).toInt().toShort()
    }
}

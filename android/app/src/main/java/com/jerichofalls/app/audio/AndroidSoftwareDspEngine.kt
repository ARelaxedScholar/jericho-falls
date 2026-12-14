package com.jerichofalls.app.audio

import android.media.audiofx.DynamicsProcessing
import android.os.Build
import com.jerichofalls.core.FfiPeqBand
import com.jerichofalls.core.FfiPeqProfile
import kotlin.math.pow

/**
 * Android 9+ (`API 28+`) software 10-band EQ & per-ear L/R balance engine
 * backed by `android.media.audiofx.DynamicsProcessing` (`SPEC.md` §4 / §5.2).
 *
 * Strictly transparent to the user:
 * - Only enabled when the user explicitly opts into "Android 10-Band DSP
 *   (this phone only)" or applies a per-ear L/R calibration trim.
 * - Never pretends to flash 10 bands onto 5-band earbud hardware.
 * - Zero audio-session mic capture (preserves stereo A2DP).
 */
class AndroidSoftwareDspEngine {

    companion object {
        const val MAX_SOFTWARE_BANDS = 10

        /** Default 10-band ISO center frequencies (Hz) for software 10-band editing. */
        val DEFAULT_10_BAND_FREQS_HZ: List<UShort> = listOf(
            31u, 62u, 125u, 250u, 500u, 1000u, 2000u, 4000u, 8000u, 16000u,
        )

        /**
         * Compute ear-safe, attenuation-only preamp headroom (`<= 0 dB`).
         *
         * Clamps any requested preamp strictly into `[-24, 0] dB` and applies
         * automatic negative headroom equal to `-max(0, maxBandBoostDb)` so
         * enabling an EQ boost never jumps louder than stock or clips.
         */
        fun computeSafePreampDb(requestedPreampDb: Float, bandGainsDb: List<Float>): Float {
            val userPreamp = if (requestedPreampDb.isFinite()) {
                requestedPreampDb.coerceIn(-24f, 0f)
            } else {
                0f
            }
            val maxBandBoostDb = bandGainsDb
                .asSequence()
                .filter { it.isFinite() }
                .map { it.coerceIn(-12f, 12f) }
                .maxOrNull()
                ?: 0f
            val autoHeadroomDb = -maxOf(0f, maxBandBoostDb)
            return minOf(userPreamp, autoHeadroomDb).coerceIn(-24f, 0f)
        }

        /** Build a neutral 10-band profile, preserving any existing bands up to 10. */
        fun expandTo10Bands(existing: FfiPeqProfile): FfiPeqProfile {
            if (existing.bands.size >= MAX_SOFTWARE_BANDS) {
                return FfiPeqProfile(
                    preampDb = existing.preampDb,
                    bands = existing.bands.take(MAX_SOFTWARE_BANDS),
                )
            }
            val padded = DEFAULT_10_BAND_FREQS_HZ.mapIndexed { idx, defaultFreq ->
                existing.bands.getOrNull(idx) ?: FfiPeqBand(
                    filterType = com.jerichofalls.core.FfiFilterType.PEAKING,
                    freqHz = defaultFreq,
                    gainDb = 0.0f,
                    q = 1.41f,
                )
            }
            return FfiPeqProfile(preampDb = existing.preampDb, bands = padded)
        }
    }

    private var engine: DynamicsProcessing? = null
    private var activeBandCount: Int = 0
    @Volatile
    var isEnabled: Boolean = false
        private set

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    /**
     * Apply a multi-band EQ profile (up to 10 bands) + optional per-ear L/R balance
     * trim (dB, negative attenuates the louder ear) to Android's global output mix
     * (`audioSessionId = 0`).
     */
    fun apply(
        profile: FfiPeqProfile,
        leftTrimDb: Float = 0.0f,
        rightTrimDb: Float = 0.0f,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val sortedBands = profile.bands
            .take(MAX_SOFTWARE_BANDS)
            .sortedBy { it.freqHz.toInt() }
        if (sortedBands.isEmpty()) {
            disable()
            return true
        }

        return runCatching {
            if (engine == null || activeBandCount != sortedBands.size) {
                release()
                val config = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    /* channelCount = */ 2,
                    /* preEqInUse = */ true,
                    /* preEqBandCount = */ sortedBands.size,
                    /* mbcInUse = */ false,
                    /* mbcBandCount = */ 0,
                    /* postEqInUse = */ false,
                    /* postEqBandCount = */ 0,
                    /* limiterInUse = */ true,
                ).build()
                engine = DynamicsProcessing(0, 0, config)
                activeBandCount = sortedBands.size
            }

            val dp = engine ?: return false
            val eq = DynamicsProcessing.Eq(true, true, sortedBands.size)
            val clampedGains = ArrayList<Float>(sortedBands.size)
            sortedBands.forEachIndexed { idx, band ->
                val nextFreq = sortedBands.getOrNull(idx + 1)?.freqHz?.toFloat()
                val cutoffHz = if (nextFreq != null) {
                    kotlin.math.sqrt(band.freqHz.toFloat() * nextFreq)
                } else {
                    20_000f
                }
                val clampedGain = if (band.gainDb.isFinite()) {
                    band.gainDb.coerceIn(-12f, 12f)
                } else {
                    0f
                }
                clampedGains.add(clampedGain)
                val eqBand = DynamicsProcessing.EqBand(
                    true,
                    cutoffHz.coerceIn(20f, 20_000f),
                    clampedGain,
                )
                eq.setBand(idx, eqBand)
            }

            // Ear-safety (`INV-EAR-SAFETY`): attenuation-only preamp (`<= 0 dB`) plus
            // automatic negative headroom so boosted bands never jump louder or clip.
            val preamp = computeSafePreampDb(profile.preampDb, clampedGains)
            dp.setPreEqAllChannelsTo(eq)
            dp.setInputGainbyChannel(0, (preamp + leftTrimDb.coerceIn(-6f, 0f)).coerceIn(-30f, 0f))
            dp.setInputGainbyChannel(1, (preamp + rightTrimDb.coerceIn(-6f, 0f)).coerceIn(-30f, 0f))

            // Soft safety limiter at -0.5 dB to prevent digital clipping on boosted bands.
            val limiter = DynamicsProcessing.Limiter(
                true, true, 0, 1.0f, 50.0f, 10.0f, -0.5f, 0.0f,
            )
            dp.setLimiterAllChannelsTo(limiter)
            dp.enabled = true
            isEnabled = true
            true
        }.getOrDefault(false)
    }

    fun disable() {
        runCatching { engine?.enabled = false }
        isEnabled = false
    }

    fun release() {
        runCatching {
            engine?.enabled = false
            engine?.release()
        }
        engine = null
        activeBandCount = 0
        isEnabled = false
    }
}

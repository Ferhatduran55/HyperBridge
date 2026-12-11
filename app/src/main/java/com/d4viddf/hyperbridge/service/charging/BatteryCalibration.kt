package com.d4viddf.hyperbridge.service.charging

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The charger a reading belongs to. Learned rates are only comparable inside one band, so the
 * negotiated power is bucketed (10 W steps) instead of stored exactly: a 67 W and a 65 W report
 * share statistics, a 67 W and a 120 W charger do not.
 */
data class ChargerBand(
    val source: ChargingSource,
    val powerBucketWatts: Int,
    val quickChargeType: Int
) {
    fun key(): String = "${source.name}|$powerBucketWatts|$quickChargeType"

    companion object {
        /** Below this the negotiated power is too noisy to bucket meaningfully. */
        private const val MIN_BUCKET_WATTS = 10

        fun of(sample: BatterySample): ChargerBand = of(
            source = when {
                sample.plugged and PLUGGED_WIRELESS != 0 -> ChargingSource.WIRELESS
                sample.plugged and PLUGGED_DOCK != 0 -> ChargingSource.DOCK
                else -> ChargingSource.WIRED
            },
            powerMaxWatts = sample.powerMaxWatts,
            quickChargeType = sample.quickChargeType
        )

        fun of(source: ChargingSource, powerMaxWatts: Int, quickChargeType: Int): ChargerBand {
            val bucket = if (powerMaxWatts < MIN_BUCKET_WATTS) {
                0
            } else {
                (powerMaxWatts / MIN_BUCKET_WATTS) * MIN_BUCKET_WATTS
            }
            return ChargerBand(source, bucket, quickChargeType.coerceIn(0, 5))
        }

        fun decodeKey(key: String): ChargerBand? {
            val parts = key.split('|')
            if (parts.size != 3) return null
            val source = runCatching { ChargingSource.valueOf(parts[0]) }.getOrNull() ?: return null
            return ChargerBand(
                source = source,
                powerBucketWatts = parts[1].toIntOrNull() ?: return null,
                quickChargeType = parts[2].toIntOrNull() ?: return null
            )
        }

        private const val PLUGGED_WIRELESS = 4
        private const val PLUGGED_DOCK = 8
    }
}

/**
 * What the app has learned about *this* phone's pack on *this* charger, as opposed to the
 * model-wide Xiaomi table the island starts with.
 *
 * [ccRateMa] is the measured constant-current rate, [cvRateMa] the measured tapered rate near
 * the top, and [cvStartPercent] where the taper begins. [coverageBits] is a 100-bit mask of the
 * percent levels actually observed, which is what drives the calibration progress.
 */
data class LearnedBandProfile(
    val band: ChargerBand,
    val ccRateMa: Int,
    val cvRateMa: Int,
    val cvStartPercent: Int,
    val capacityMah: Int,
    val samples: Int,
    /** Pack current seen while discharging, in mA (negative), for consumption estimates. */
    val dischargeMa: Int,
    val dischargeSamples: Int,
    val percentLow: Int,
    val percentHigh: Int,
    val coverageBits: Long,
    val coverageBitsHigh: Long,
    val updatedAtMs: Long,
    /**
     * Evidence required before these rates outvote the Xiaomi table. Comes from the user's
     * declared usage profile: a heavily loaded phone sees noisier current, so it needs more.
     */
    val minSamplesForProfile: Int = ChargeProfileLearner.MIN_SAMPLES_FOR_PROFILE
) {
    /** True once there is enough data to trust the learned rates over the Xiaomi defaults. */
    val isUsable: Boolean get() = samples >= minSamplesForProfile

    /** Fraction (0..1) of the charge curve observed. */
    val coverage: Double get() = coverageOf(coverageBits, coverageBitsHigh)

    /** 0..1 blend factor: more samples and more coverage means the learned curve wins. */
    val confidence: Double
        get() {
            val sampleScore = (samples.toDouble() / (minSamplesForProfile * 4)).coerceIn(0.0, 1.0)
            return (coverage * 0.55 + sampleScore * 0.45).coerceIn(0.0, 1.0)
        }

    /** The Xiaomi-shaped rate pair the estimator can consume directly. */
    fun toChargeRates(): XiaomiChargeRates = XiaomiChargeRates(
        fastRateMa = ccRateMa.coerceIn(200, 40_000),
        cvRateMa = cvRateMa.coerceIn(100, 20_000)
    )

    fun encode(): String = listOf(
        "v1",
        band.key(),
        ccRateMa,
        cvRateMa,
        cvStartPercent,
        capacityMah,
        samples,
        dischargeMa,
        dischargeSamples,
        percentLow,
        percentHigh,
        coverageBits.toString(16),
        coverageBitsHigh.toString(16),
        updatedAtMs,
        minSamplesForProfile
    ).joinToString(";")

    companion object {
        const val VERSION = "v1"

        fun coverageOf(lowBits: Long, highBits: Long): Double {
            val observed = java.lang.Long.bitCount(lowBits) + java.lang.Long.bitCount(highBits)
            return (observed.toDouble() / 100.0).coerceIn(0.0, 1.0)
        }

        fun decode(encoded: String): LearnedBandProfile? {
            val parts = encoded.split(';')
            // v1 bands written before usage profiles existed have no threshold field: accept both
            // widths so an upgrade never throws away what the user already calibrated.
            if (parts.size !in 14..15 || parts[0] != VERSION) return null
            val band = ChargerBand.decodeKey(parts[1]) ?: return null
            return LearnedBandProfile(
                band = band,
                ccRateMa = parts[2].toIntOrNull() ?: return null,
                cvRateMa = parts[3].toIntOrNull() ?: return null,
                cvStartPercent = parts[4].toIntOrNull() ?: return null,
                capacityMah = parts[5].toIntOrNull() ?: return null,
                samples = parts[6].toIntOrNull() ?: return null,
                dischargeMa = parts[7].toIntOrNull() ?: return null,
                dischargeSamples = parts[8].toIntOrNull() ?: return null,
                percentLow = parts[9].toIntOrNull() ?: return null,
                percentHigh = parts[10].toIntOrNull() ?: return null,
                coverageBits = parts[11].toLongOrNull(16) ?: return null,
                coverageBitsHigh = parts[12].toLongOrNull(16) ?: return null,
                updatedAtMs = parts[13].toLongOrNull() ?: return null,
                minSamplesForProfile = parts.getOrNull(14)?.toIntOrNull()
                    ?: ChargeProfileLearner.MIN_SAMPLES_FOR_PROFILE
            )
        }
    }
}

/**
 * Every learned charger band, plus the pack capacity they were measured against.
 *
 * Serialised as a versioned, `\n`-separated list; because it is plain text it survives backup,
 * is trivial to log in bug reports and needs no JSON dependency in a class that must stay
 * testable on a plain JVM.
 */
data class LearnedBatteryProfile(
    val bands: Map<String, LearnedBandProfile> = emptyMap(),
    val deviceCapacityMah: Int = 0
) {
    val bestBand: LearnedBandProfile?
        get() = bands.values.filter { it.isUsable }.maxByOrNull { it.confidence }

    fun forSample(sample: BatterySample): LearnedBandProfile? =
        bands[ChargerBand.of(sample).key()]?.takeIf { it.isUsable }

    fun coverage(): Double = bestBand?.coverage ?: 0.0

    fun totalSamples(): Int = bands.values.sumOf { it.samples }

    fun encode(): String {
        val header = "profile;$ENCODING_VERSION;$deviceCapacityMah"
        // Keep discharge-only bands too: they carry the consumption baseline, which is the only
        // data some chargers (or a user who never fully charges) will ever produce.
        return (listOf(header) +
            bands.values.filter { it.samples > 0 || it.dischargeSamples > 0 }.map { it.encode() })
            .joinToString("\n")
    }

    companion object {
        const val ENCODING_VERSION = 1
        val EMPTY = LearnedBatteryProfile()

        fun decode(encoded: String?): LearnedBatteryProfile {
            if (encoded.isNullOrBlank()) return EMPTY
            val lines = encoded.lineSequence().filter { it.isNotBlank() }.toList()
            if (lines.isEmpty()) return EMPTY
            val header = lines.first().split(';')
            if (header.size != 3 || header[0] != "profile" || header[1] != ENCODING_VERSION.toString()) {
                return EMPTY
            }
            val capacity = header[2].toIntOrNull() ?: 0
            val bands = lines.drop(1).mapNotNull { LearnedBandProfile.decode(it) }
            return LearnedBatteryProfile(bands.associateBy { it.band.key() }, capacity)
        }
    }
}

/** Progress shown by the calibration card in settings. */
data class CalibrationProgress(
    val coverage: Double,
    val confidence: Double,
    val samples: Int,
    val percentLow: Int,
    val percentHigh: Int,
    val chargerLabel: String,
    val isCalibrated: Boolean,
    val ccRateMa: Int,
    val dischargeMa: Int
) {
    val coveragePercent: Int get() = (coverage * 100).roundToInt().coerceIn(0, 100)
    val confidencePercent: Int get() = (confidence * 100).roundToInt().coerceIn(0, 100)

    companion object {
        val EMPTY = CalibrationProgress(0.0, 0.0, 0, 0, 0, "", false, 0, 0)
    }
}

/**
 * Learns this device's real charge curve while the phone charges — the app-side equivalent of a
 * first-run calibration pass, without asking the user for anything they cannot read off the
 * phone.
 *
 * Xiaomi's table in [XiaomiChargeRates] is a good population average, but every pack ages
 * differently: a two-year-old battery takes noticeably less current at 80% than a new one. By
 * recording the current the gauge actually reports at each percent step, the estimator can
 * replace the table with measured numbers and shrink its worst case from ~1 % to a few tenths.
 *
 * Cheap on purpose: one small update per battery broadcast, a fixed amount of state per charger
 * band, and the result is a handful of integers.
 */
class ChargeProfileLearner(
    /** Evidence the learner needs before it trusts a band; raised for heavy-use profiles. */
    private var minSamplesForProfile: Int = MIN_SAMPLES_FOR_PROFILE
) {

    private val bands = mutableMapOf<String, MutableBand>()
    private var deviceCapacityMah = 0

    /**
     * This device's own voltage behaviour, observed from the readings it already produces. Pure
     * bookkeeping: no extra sensor, no extra poll.
     */
    @Volatile
    var voltageAnchors: VoltageAnchors = VoltageAnchors.EMPTY
        private set

    /**
     * Power the phone itself uses while charging, measured as the difference between what the
     * charger supplies and what the pack receives. Only meaningful with a cable connected, which
     * is the only state this feature ever reasons about.
     */
    @Volatile
    var loadModel: ChargingLoadModel = ChargingLoadModel.DEFAULT
        private set

    /**
     * What the user told us on first run. It does not just decorate the UI: the capacity the
     * estimator divides by, and how much evidence a band needs before it is believed, both come
     * from here.
     */
    var configuration: BatteryConfiguration = BatteryConfiguration.DEFAULT
        set(value) {
            field = value
            minSamplesForProfile = value.usageProfile.minSamplesForTrust
            if (value.effectiveCapacityMah in MIN_CAPACITY_MAH..MAX_CAPACITY_MAH) {
                deviceCapacityMah = value.effectiveCapacityMah
            }
            // Resume from anchors a previous run already stored, so a restart does not throw the
            // device's own curve away and fall back to the generic one.
            if (value.hasVoltageAnchors && !voltageAnchors.hasRestingPair) {
                voltageAnchors = value.voltageAnchors()
            }
        }

    private class MutableBand(val band: ChargerBand) {
        var ccSumMa = 0.0
        var ccSamples = 0
        var cvSumMa = 0.0
        var cvSamples = 0
        var dischargeSumMa = 0.0
        var dischargeSamples = 0
        var cvStartPercent = DEFAULT_CV_START
        var percentLow = 100
        var percentHigh = 0
        var lowBits = 0L
        var highBits = 0L
        var updatedAtMs = 0L

        fun observePercent(percent: Int) {
            percentLow = min(percentLow, percent)
            percentHigh = max(percentHigh, percent)
            if (percent in 0..99) {
                if (percent < 64) lowBits = lowBits or (1L shl percent)
                else highBits = highBits or (1L shl (percent - 64))
            }
        }
    }

    /**
     * Feeds one reading. [currentMa] is charging-positive; discharge readings feed the
     * consumption baseline instead. Silently ignores samples that cannot teach anything.
     */
    fun onSample(sample: BatterySample, currentMa: Double?) {
        // A capacity the user confirmed outranks the rounded figure PowerProfile reports.
        if (!configuration.configured &&
            sample.designCapacityMah in MIN_CAPACITY_MAH..MAX_CAPACITY_MAH
        ) {
            deviceCapacityMah = sample.designCapacityMah
        }
        val current = currentMa ?: return
        if (abs(current) < MIN_CURRENT_MA) return
        val percent = sample.rawPercent.coerceIn(0, 100)
        val charging = current > 0

        if (!charging) {
            val band = bands.getOrPut(ChargerBand.of(sample).key()) { MutableBand(ChargerBand.of(sample)) }
            band.dischargeSumMa += abs(current)
            band.dischargeSamples++
            band.updatedAtMs = sample.timestampMs
            return
        }

        // What the phone keeps for itself: input power minus the power entering the pack. Both
        // figures are already known here, so this costs one subtraction per reading.
        val voltFactor = sample.voltageMillivolts.takeIf { it > 0 }?.let {
            if (it < 20) it.toDouble() else it / 1000.0
        }
        if (voltFactor != null && sample.powerMaxWatts > 0) {
            loadModel = loadModel.observe(
                chargerWatts = sample.powerMaxWatts.toDouble(),
                netWatts = current / 1000.0 * voltFactor
            )
        }

        val band = bands.getOrPut(ChargerBand.of(sample).key()) { MutableBand(ChargerBand.of(sample)) }
        band.observePercent(percent)
        // Constant current below the taper, tapered current in the CV zone; the boundary is
        // re-estimated as data arrives so it adapts to packs that start tapering early.
        if (percent <= band.cvStartPercent - CV_ZONE_MARGIN) {
            band.ccSumMa += current
            band.ccSamples++
        } else if (percent >= band.cvStartPercent) {
            band.cvSumMa += current
            band.cvSamples++
        }
        // Once both zones have data, move the taper point to where current actually drops off.
        if (band.ccSamples >= MIN_SAMPLES_FOR_TAU && band.cvSamples >= MIN_SAMPLES_FOR_TAU) {
            val ccAvg = band.ccSumMa / band.ccSamples
            val cvAvg = band.cvSumMa / band.cvSamples
            if (ccAvg > 0 && cvAvg / ccAvg < TAPER_RATIO) {
                band.cvStartPercent = min(band.cvStartPercent, max(MIN_CV_START, percent))
            }
        }
        band.updatedAtMs = sample.timestampMs
    }

    /**
     * Folds one reading's voltage into this device's anchors. Called for every reading, plugged or
     * not: the resting side of the curve can only be learned while the phone is off the charger,
     * and that is the side the user's complaint is about.
     */
    fun observeVoltage(sample: BatterySample) {
        val mv = sample.voltageMillivolts
        if (mv <= 0) return
        val volts = if (mv < 20) mv.toDouble() else mv / 1000.0
        voltageAnchors = voltageAnchors.observe(
            volts = volts,
            percent = sample.rawPercent.coerceIn(0, 100),
            // A cable connected is not the same as current flowing: a full pack on the charger
            // sits high without taking charge, which is exactly the offset the user sees
            // (4.5 V plugged, 4.3-4.4 V unplugged).
            charging = sample.plugged != 0
        )
    }

    /** Progress for the UI, for the charger currently in use (or the best one learned so far). */
    fun progress(sample: BatterySample?): CalibrationProgress {
        val band = sample?.let { bands[ChargerBand.of(it).key()] } ?: bands.values.maxByOrNull { it.ccSamples }
        if (band == null) return CalibrationProgress.EMPTY
        val coverage = LearnedBandProfile.coverageOf(band.lowBits, band.highBits)
        val profile = band.toProfile()
        return CalibrationProgress(
            coverage = coverage,
            confidence = profile.confidence,
            samples = band.ccSamples + band.cvSamples,
            percentLow = if (band.ccSamples > 0) band.percentLow else 0,
            percentHigh = if (band.ccSamples > 0) band.percentHigh else 0,
            chargerLabel = band.band.label(),
            isCalibrated = profile.isUsable,
            ccRateMa = profile.ccRateMa,
            dischargeMa = profile.dischargeMa
        )
    }

    fun snapshot(): LearnedBatteryProfile = LearnedBatteryProfile(
        bands = bands.values
            .filter { it.ccSamples > 0 || it.dischargeSamples > 0 }
            .associate { it.band.key() to it.toProfile() },
        deviceCapacityMah = deviceCapacityMah
    )

    /** Restores a previously learned profile so calibration continues instead of restarting. */
    fun restore(profile: LearnedBatteryProfile) {
        profile.bands.values.forEach { learned ->
            val band = MutableBand(learned.band)
            band.percentLow = learned.percentLow
            band.percentHigh = learned.percentHigh
            band.lowBits = learned.coverageBits
            band.highBits = learned.coverageBitsHigh
            band.cvStartPercent = learned.cvStartPercent
            band.updatedAtMs = learned.updatedAtMs
            // Preserve the averaged rates faithfully by seeding the sums with one sample each.
            band.ccSamples = 0
            band.ccSumMa = 0.0
            if (learned.ccRateMa > 0 && learned.samples > 0) {
                band.ccSamples = learned.samples
                band.ccSumMa = learned.ccRateMa.toDouble() * learned.samples
            }
            if (learned.cvRateMa > 0 && learned.samples > 0) {
                band.cvSamples = learned.samples
                band.cvSumMa = learned.cvRateMa.toDouble() * learned.samples
            }
            if (learned.dischargeSamples > 0) {
                band.dischargeSamples = learned.dischargeSamples
                band.dischargeSumMa = abs(learned.dischargeMa).toDouble() * learned.dischargeSamples
            }
            bands[learned.band.key()] = band
        }
        if (profile.deviceCapacityMah in MIN_CAPACITY_MAH..MAX_CAPACITY_MAH) {
            deviceCapacityMah = profile.deviceCapacityMah
        }
    }

    fun reset() {
        bands.clear()
        deviceCapacityMah = 0
        voltageAnchors = VoltageAnchors.EMPTY
        loadModel = ChargingLoadModel.DEFAULT
    }

    private fun MutableBand.toProfile(): LearnedBandProfile {
        val ccRate = if (ccSamples > 0) (ccSumMa / ccSamples).roundToInt() else 0
        val cvRate = when {
            cvSamples > 0 -> (cvSumMa / cvSamples).roundToInt()
            ccRate > 0 -> (ccRate * DEFAULT_CV_RATIO).roundToInt()
            else -> 0
        }
        val discharge = if (dischargeSamples > 0) (dischargeSumMa / dischargeSamples).roundToInt() else 0
        return LearnedBandProfile(
            band = band,
            ccRateMa = ccRate,
            cvRateMa = cvRate,
            cvStartPercent = cvStartPercent,
            capacityMah = deviceCapacityMah,
            samples = ccSamples + cvSamples,
            dischargeMa = -abs(discharge),
            dischargeSamples = dischargeSamples,
            percentLow = percentLow,
            percentHigh = percentHigh,
            coverageBits = lowBits,
            coverageBitsHigh = highBits,
            updatedAtMs = updatedAtMs,
            minSamplesForProfile = minSamplesForProfile
        )
    }

    companion object {
        /** Enough constant-current readings for a stable average. */
        const val MIN_SAMPLES_FOR_PROFILE = 24
        private const val MIN_SAMPLES_FOR_TAU = 6
        private const val MIN_CURRENT_MA = 25.0
        private const val MIN_CAPACITY_MAH = BatteryConfiguration.MIN_CAPACITY_MAH
        private const val MAX_CAPACITY_MAH = BatteryConfiguration.MAX_CAPACITY_MAH
        private const val CV_ZONE_MARGIN = 5
        private const val DEFAULT_CV_START = 90
        private const val MIN_CV_START = 70
        private const val DEFAULT_CV_RATIO = 0.6
        private const val TAPER_RATIO = 0.62
    }
}

/** Human-readable band name for the calibration card. */
fun ChargerBand.label(): String = when (source) {
    ChargingSource.WIRELESS -> if (powerBucketWatts > 0) "Wireless ${powerBucketWatts}W" else "Wireless"
    ChargingSource.DOCK -> "Dock"
    ChargingSource.WIRED -> if (powerBucketWatts > 0) "Wired ${powerBucketWatts}W" else "Wired"
}

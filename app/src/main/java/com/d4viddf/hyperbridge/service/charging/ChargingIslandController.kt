package com.d4viddf.hyperbridge.service.charging

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.d4viddf.hyperbridge.R
import com.d4viddf.hyperbridge.data.AppPreferences
import com.d4viddf.hyperbridge.data.battery.BatteryStatsRange
import com.d4viddf.hyperbridge.data.battery.BatteryStatsRepository
import com.d4viddf.hyperbridge.data.db.AppDatabase
import com.d4viddf.hyperbridge.data.theme.ThemeRepository
import com.d4viddf.hyperbridge.integration.xiaomi.KEYGUARD_ISLAND_PROPERTY
import com.d4viddf.hyperbridge.models.ChargingDesignConfig
import com.d4viddf.hyperbridge.service.BridgeNotificationChannels
import com.d4viddf.hyperbridge.service.translators.ChargingTranslator
import com.d4viddf.hyperbridge.util.ShizukuManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.milliseconds

/**
 * Charging status island. There is no source notification to bridge, so like the VPN island
 * this controller owns its notification: it follows the sticky battery broadcast, polls the
 * charge current while plugged in (the broadcast does not fire for current changes), and
 * cancels the island as soon as the charger is removed.
 *
 * HyperOS hides islands while the keyguard is up. With "show on lock screen" on, a second
 * notification with islandProperty 0 is posted while locked: SystemUI keeps that one at the
 * cutout. It only works when added with the screen on. While it is up the regular island is
 * withdrawn, and on unlock the two swap back.
 */
class ChargingIslandController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val preferences: AppPreferences,
    private val themeRepository: ThemeRepository,
    private val onIslandActiveChanged: (Boolean) -> Unit = {}
) {
    private val batteryManager = context.getSystemService(BatteryManager::class.java)
    private val keyguardManager = context.getSystemService(KeyguardManager::class.java)
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val translator = ChargingTranslator(context, themeRepository)
    private val mutex = Mutex()

    @Volatile private var enabled = false
    /** True while the island itself is switched on; statistics can run without it. */
    @Volatile private var islandEnabled = false
    @Volatile private var lockscreenEnabled = false
    @Volatile private var design = ChargingDesignConfig()
    private var receiverRegistered = false
    private var lastBatteryIntent: Intent? = null
    private var lastQuickChargeIntent: Intent? = null
    private val recentCurrentSamples = ArrayDeque<Int>(MAX_CURRENT_SAMPLES)
    private val designCapacityMah: Int by lazy { readDesignCapacityMah(context) }

    /** Platform power-model constants, read once; they are static for the life of the process. */
    private val powerProfileConstants: List<Pair<String, Int>> by lazy { readPowerProfileConstants(context) }

    /** Fuses the coarse system percentage with the gauge counter into a fractional value. */
    private val estimator = BatteryPercentEstimator()
    private val statsRepository: BatteryStatsRepository by lazy {
        BatteryStatsRepository(AppDatabase.getDatabase(context).batteryStatsDao())
    }
    /** Learns this device's real charge curve from the readings the island already collects. */
    private val calibrationLearner = ChargeProfileLearner()
    private var profileWriteCounter = 0

    private val sessionTracker: LiveSessionTracker by lazy {
        LiveSessionTracker(designCapacityMah.takeIf { it > 0 } ?: BatteryPercentEstimator.DEFAULT_CAPACITY_MAH)
    }

    @Volatile private var statsEnabled = true

    /** Last raw CURRENT_NOW exactly as the kernel returned it, for the diagnostics panel. */
    @Volatile private var lastRawCurrent: Int = 0
    /** Last pack voltage from a reading, for the diagnostics panel. */
    @Volatile private var lastVolts: Double = 0.0
    @Volatile private var calibrationEnabled = true
    @Volatile private var plan = ChargingPerformancePlan.DEFAULT
    /** Plugged in but the load is winning; statistics and the UI label the session accordingly. */
    @Volatile private var supplyLimited = false
    /** What the user confirmed about their pack; fed to the learner and the estimator. */
    @Volatile private var batteryConfig = BatteryConfiguration.DEFAULT
    @Volatile private var calibrationProgress: CalibrationProgress = CalibrationProgress.EMPTY
    private var shownState: ChargingState? = null
    private var notificationPosted = false
    private var lockscreenShownState: ChargingState? = null
    private var reportedActive = false
    private var pollJob: Job? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> lastBatteryIntent = intent
                ACTION_QUICK_CHARGE_TYPE -> lastQuickChargeIntent = intent
                Intent.ACTION_POWER_DISCONNECTED -> {
                    lastQuickChargeIntent = null
                    recentCurrentSamples.clear()
                }
            }
            val woke = intent.action == Intent.ACTION_SCREEN_ON
            scope.launch { refresh(recheckLockscreen = woke) }
        }
    }

    fun start() {
        // Seed from the last known values so the battery broadcast is registered immediately
        // (the flows only re-emit once Room has been queried, which can take a while).
        islandEnabled = preferences.getChargingIslandEnabledSync()
        statsEnabled = preferences.getChargingStatsEnabledSync()
        calibrationEnabled = preferences.getChargingCalibrationEnabledSync()
        plan = preferences.getChargingPerformancePlanSync()
        batteryConfig = preferences.getChargingBatteryConfigSync()
        calibrationLearner.configuration = batteryConfig
        calibrationLearner.restore(preferences.getChargingLearnedProfileSync())
        ChargingStateResolver.voltageModel = modelFor(batteryConfig)
        ChargingStateResolver.loadModel =
            ChargingLoadModel.of(batteryConfig, calibrationLearner.loadModel)
        activeController = this
        estimator.learnedProfile = calibrationLearner.snapshot()
        design = preferences.getChargingDesignSync()
        syncListening()
        scope.launch {
            preferences.chargingIslandEnabledFlow.collectLatest { shouldEnable ->
                islandEnabled = shouldEnable
                syncListening()
            }
        }
        scope.launch { runCatching { statsRepository.prune() } }
        scope.launch {
            preferences.chargingCalibrationEnabledFlow.collectLatest { on ->
                calibrationEnabled = on
                // What was already learned stays valid; the switch only stops new samples.
                estimator.learnedProfile = if (on) calibrationLearner.snapshot() else LearnedBatteryProfile.EMPTY
            }
        }
        scope.launch {
            preferences.chargingBatteryConfigFlow.collectLatest { config ->
                batteryConfig = config
                calibrationLearner.configuration = config
                // The voltage curve follows what this device has been measured to do, falling
                // back to the generic shape only until the first anchors arrive.
                ChargingStateResolver.voltageModel = modelFor(config)
                ChargingStateResolver.loadModel =
                    ChargingLoadModel.of(config, calibrationLearner.loadModel)
                estimator.learnedProfile = calibrationLearner.snapshot()
                refresh()
            }
        }
        scope.launch {
            preferences.chargingPerformancePlanFlow.collectLatest { newPlan ->
                val changed = newPlan != plan
                plan = newPlan
                // Re-shape the polling loop, if it is running at all.
                if (changed) {
                    pollJob?.cancel()
                    pollJob = null
                    if (enabled) ensurePolling()
                }
            }
        }
        scope.launch {
            preferences.chargingIslandLockscreenFlow.collectLatest { show ->
                lockscreenEnabled = show
                refresh()
            }
        }
        scope.launch {
            preferences.chargingStatsEnabledFlow.collectLatest { on ->
                statsEnabled = on
                if (!on) {
                    // Close whatever stretch is open so the numbers stay complete.
                    sessionTracker.finish(System.currentTimeMillis())?.let { session ->
                        scope.launch { persist(session) }
                    }
                }
                syncListening()
            }
        }
        scope.launch {
            preferences.chargingDesignFlow.collectLatest { newDesign ->
                val changed = design != newDesign
                design = newDesign
                if (changed) {
                    mutex.withLock {
                        shownState = null
                        lockscreenShownState = null
                    }
                    refresh()
                }
            }
        }
    }

    /**
     * The battery broadcast is needed both to draw the island and to record statistics, so the
     * receiver stays registered while either of them is on. That way a user who turns the island
     * off but keeps statistics enabled still gets charge/discharge history.
     *
     * When **both** are off this becomes a strict no-op, which is what makes "off" mean off:
     * the receiver is unregistered, the polling job cancelled, the notification withdrawn and no
     * further battery reads are made, so nothing behind the feature can keep a wakelock or burn
     * cycles. That invariant is asserted by [isFullyIdle] and covered by a unit test.
     */
    private fun syncListening() {
        val shouldListen = islandEnabled || statsEnabled
        enabled = shouldListen
        if (shouldListen) {
            registerReceiver()
        } else {
            unregisterReceiver()
            stopPolling()
            scope.launch { mutex.withLock { clear() } }
        }
        if (shouldListen) scope.launch { refresh() }
    }

    /** Cancels the extra polling loop without touching the receiver (used on stop and on disable). */
    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    /**
     * True when the feature holds no resources at all: no receiver, no polling, no notification.
     * Exposed so the "disabled means idle" guarantee can be checked instead of assumed.
     */
    fun isFullyIdle(): Boolean =
        !enabled && !receiverRegistered && pollJob?.isActive != true && !notificationPosted

    fun stop() {
        if (activeController === this) activeController = null
        enabled = false
        unregisterReceiver()
        stopPolling()
        recentCurrentSamples.clear()
        shownState = null
        estimator.reset()
        publishLive(null)
        // Flush everything learned so a restart continues the calibration instead of restarting.
        scope.launch {
            runCatching { preferences.setChargingLearnedProfile(calibrationLearner.snapshot()) }
        }
        // Close the open session so the time spent charging is not lost on a service restart.
        sessionTracker.finish(System.currentTimeMillis())?.let { session ->
            scope.launch { persist(session) }
        }
        cancelIsland()
        cancelLockscreenIsland()
    }

    /**
     * One calibration step per reading. The profile is re-applied to the estimator as soon as it
     * changes (so the very next estimate uses the measured rates) and persisted every
     * [PROFILE_WRITE_INTERVAL] samples to keep the settings table cool.
     */
    private fun observeForCalibration(sample: BatterySample, reading: PreciseBatteryReading) {
        calibrationLearner.onSample(sample, reading.currentMa)
        calibrationProgress = calibrationLearner.progress(sample)
        profileWriteCounter++
        if (profileWriteCounter % PROFILE_WRITE_INTERVAL == 0) {
            val snapshot = calibrationLearner.snapshot()
            estimator.learnedProfile = snapshot
            scope.launch { runCatching { preferences.setChargingLearnedProfile(snapshot) } }
            persistAnchorsIfNeeded()
            refreshLoadModel()
        }
    }

    /** The voltage model for this device: measured anchors first, generic shape as fallback. */
    private fun modelFor(config: BatteryConfiguration): BatteryVoltageModel =
        BatteryVoltageModel.of(config, mergedAnchors(config))

    /**
     * Anchors learned this run, or the ones a previous run already stored. Nothing here is
     * requested from the user: it is read off the voltage the phone reports with every broadcast.
     */
    private fun mergedAnchors(config: BatteryConfiguration): VoltageAnchors {
        val learned = calibrationLearner.voltageAnchors
        if (learned.hasRestingPair || learned.hasChargingFull) return learned
        return config.voltageAnchors()
    }

    /** Persists the anchors once they are worth keeping, without waiting for a full charge. */
    /**
     * Publishes the learned charging draw to the resolver as soon as it is measured, so the watts
     * shown and the rate mirror the split within a few readings rather than at the next restart.
     */
    private fun refreshLoadModel() {
        val model = ChargingLoadModel.of(batteryConfig, calibrationLearner.loadModel)
        ChargingStateResolver.loadModel = model
    }

    private fun persistAnchorsIfNeeded() {
        val anchors = calibrationLearner.voltageAnchors
        if (!anchors.hasChargingFull && !anchors.hasRestingPair) return
        val current = batteryConfig
        if (current.measuredEmptyVolts == anchors.restingEmptyVolts &&
            current.measuredFullVolts == anchors.restingFullVolts &&
            current.chargingFullVolts == anchors.chargingFullVolts
        ) {
            return
        }
        val updated = current.withVoltageAnchors(anchors)
        batteryConfig = updated
        ChargingStateResolver.voltageModel = modelFor(updated)
        scope.launch { runCatching { preferences.setChargingBatteryConfig(updated) } }
    }

    /** Drops everything learned, in memory and on disk, and re-arms the estimator with defaults. */
    private fun resetCalibration() {
        calibrationLearner.reset()
        estimator.learnedProfile = LearnedBatteryProfile.EMPTY
        val cleared = batteryConfig.copy(
            measuredEmptyVolts = 0.0,
            measuredFullVolts = 0.0,
            chargingFullVolts = 0.0,
            restingSagVolts = 0.0,
            voltageSamples = 0
        )
        batteryConfig = cleared
        ChargingStateResolver.voltageModel = BatteryVoltageModel.of(cleared)
        scope.launch { runCatching { preferences.setChargingBatteryConfig(cleared) } }
        calibrationProgress = CalibrationProgress.EMPTY
        profileWriteCounter = 0
        publishLive(lastLiveState)
        scope.launch { runCatching { preferences.setChargingLearnedProfile(LearnedBatteryProfile.EMPTY) } }
    }

    private fun publishLive(state: ChargingState?) {
        lastLiveState = state
        lastCalibrationProgress = calibrationProgress
        lastConfiguration = batteryConfig
        publishDeviceReadings()
    }

    /**
     * Mirrors what the phone reported, so the diagnostics panel can show a real evidence trail.
     * Cheap: a handful of assignments from values already in hand.
     */
    private fun publishDeviceReadings() {
        val anchors = calibrationLearner.voltageAnchors
        lastDeviceReadings = DeviceReadings(
            deviceLabel = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim(),
            androidLabel = "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
            systemCapacityMah = designCapacityMah,
            configuredCapacityMah = batteryConfig.effectiveCapacityMah,
            currentUnitLabel = DeviceReadings.currentUnitFor(lastRawCurrent),
            rawCurrent = lastRawCurrent,
            emptyVolts = anchors.restingEmptyVolts,
            fullVolts = anchors.restingFullVolts,
            chargingFullVolts = anchors.chargingFullVolts,
            sagVolts = anchors.restingSagVolts,
            voltageSamples = anchors.samples,
            lastVolts = lastVolts,
            chargingDrawWatts = calibrationLearner.loadModel.drawWatts,
            chargingDrawSamples = calibrationLearner.loadModel.samples,
            powerProfileConstants = powerProfileConstants
        )
    }

    private suspend fun persist(session: BatterySession) {
        if (!statsEnabled) return
        runCatching { statsRepository.record(session) }
        refreshMeasuredCapacity()
    }

    /**
     * Re-derives the true pack capacity from the recorded sessions. Cheap (a range query and some
     * arithmetic) and only runs when a session closes, so it costs nothing in steady state.
     */
    private suspend fun refreshMeasuredCapacity() {
        runCatching {
            val snapshot = statsRepository.snapshot(BatteryStatsRange.MONTH)
            val estimate = BatteryCapacityEstimator.estimate(snapshot.sessions)
            lastMeasuredCapacityMah = estimate?.takeIf {
                BatteryCapacityEstimator.confidence(snapshot.sessions) >= MEASURED_CAPACITY_MIN_CONFIDENCE
            }
            lastUsageInsight = UsageInsight.analyze(
                snapshot.sessions,
                batteryConfig.effectiveCapacityMah,
                calibrationLearner.loadModel
            )
        }
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(ACTION_QUICK_CHARGE_TYPE)
        }
        // ACTION_BATTERY_CHANGED and ACTION_QUICK_CHARGE_TYPE are sticky broadcasts.
        lastBatteryIntent = ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        lastQuickChargeIntent = runCatching {
            ContextCompat.registerReceiver(
                context,
                null,
                IntentFilter(ACTION_QUICK_CHARGE_TYPE),
                ContextCompat.RECEIVER_EXPORTED
            )
        }.getOrNull()
        receiverRegistered = true
        scope.launch { refresh() }
    }

    private fun unregisterReceiver() {
        if (receiverRegistered) runCatching { context.unregisterReceiver(receiver) }
        receiverRegistered = false
        lastBatteryIntent = null
        lastQuickChargeIntent = null
        recentCurrentSamples.clear()
    }

    private fun currentState(): ChargingState? {
        val intent = lastBatteryIntent ?: return null
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        if (plugged == 0) {
            recentCurrentSamples.clear()
            // Sample the unplugged state too: it closes the charge session and opens the
            // discharge one (that is what the consumption statistics are made of) and it keeps
            // the estimator's clock and current integration running, so the tenths keep moving
            // while the phone is unplugged instead of coming back frozen on `.0`.
            val discharging = batterySample(
                plugged = 0,
                status = BatteryManager.BATTERY_STATUS_DISCHARGING,
                current = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            )
            val precise = estimator.update(discharging)
            trackSession(discharging, precise)
            publishLive(null)
            return null
        }
        val rawCurrentNow = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            ?.takeIf { it != 0 && it != Int.MIN_VALUE && it != Int.MAX_VALUE }
            ?: batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
                ?.takeIf { it != 0 && it != Int.MIN_VALUE && it != Int.MAX_VALUE }
        lastRawCurrent = rawCurrentNow ?: 0
        val smoothedCurrent = smoothCurrent(rawCurrentNow)

        val quickChargeIntent = lastQuickChargeIntent ?: runCatching {
            ContextCompat.registerReceiver(
                context,
                null,
                IntentFilter(ACTION_QUICK_CHARGE_TYPE),
                ContextCompat.RECEIVER_EXPORTED
            )
        }.getOrNull()?.also { lastQuickChargeIntent = it }

        val powerMaxWatts = quickChargeIntent?.getIntExtra(EXTRA_POWER_MAX, 0) ?: 0
        val quickChargeType = quickChargeIntent?.getIntExtra(EXTRA_QUICK_CHARGE_TYPE, 0) ?: 0

        val chargeCounter = intent.getIntExtra(EXTRA_CHARGE_COUNTER, 0).takeIf { it > 0 }
            ?: batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
                ?.takeIf { it > 0 }
            ?: 0

        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val sample = batterySample(plugged = plugged, status = status, current = smoothedCurrent)
        voltageVolts(sample).takeIf { it > 0.0 }?.let { lastVolts = it }
        val precise = estimator.update(sample)
        trackSession(sample, precise)

        return ChargingStateResolver.resolve(
            plugged = plugged,
            status = status,
            level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0),
            scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100),
            voltageMillivolts = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0),
            currentNow = smoothedCurrent,
            chargeTimeRemainingMillis = batteryManager?.computeChargeTimeRemaining() ?: -1L,
            powerMaxWatts = powerMaxWatts,
            quickChargeType = quickChargeType,
            maxChargingCurrentMicroamps = intent.getIntExtra(EXTRA_MAX_CHARGING_CURRENT, 0),
            maxChargingVoltageMicrovolts = intent.getIntExtra(EXTRA_MAX_CHARGING_VOLTAGE, 0),
            chargeCounterMicroampHours = chargeCounter,
            designCapacityMah = designCapacityMah,
            speedMode = design.speedMode,
            precise = precise
        )?.also {
            supplyLimited = it.isSupplyLimited
            publishLive(it)
        }
    }

    /** Builds a platform-independent sample for the estimator and the session tracker. */
    private fun batterySample(
        plugged: Int,
        status: Int,
        current: Int? = null
    ): BatterySample {
        val intent = lastBatteryIntent
        val charging = plugged != 0 && status == BatteryManager.BATTERY_STATUS_CHARGING
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val rawPercent = if (level >= 0 && scale > 0) level * 100 / scale else 0
        val quickChargeIntent = lastQuickChargeIntent
        val chargeCounter = intent?.getIntExtra(EXTRA_CHARGE_COUNTER, 0)?.takeIf { it > 0 }
            ?: batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
                ?.takeIf { it > 0 }
            ?: 0
        return BatterySample(
            timestampMs = android.os.SystemClock.elapsedRealtime(),
            rawPercent = rawPercent,
            chargeCounterMicroampHours = chargeCounter.takeIf { it > 0 },
            currentMa = BatteryPercentEstimator.normalizeCurrentMa(current, charging = charging || plugged != 0),
            voltageMillivolts = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0,
            status = status,
            plugged = plugged,
            powerMaxWatts = quickChargeIntent?.getIntExtra(EXTRA_POWER_MAX, 0) ?: 0,
            quickChargeType = quickChargeIntent?.getIntExtra(EXTRA_QUICK_CHARGE_TYPE, 0) ?: 0,
            designCapacityMah = designCapacityMah
        )
    }

    /**
     * Feeds the session tracker and persists any session it closes. Statistics are best-effort:
     * a database failure must never stop the island from updating.
     */
    private fun trackSession(sample: BatterySample, precise: PreciseBatteryReading? = null) {
        val reading = precise ?: estimator.update(sample) ?: return
        if (calibrationEnabled) {
            // Voltage is learned from plugged *and* unplugged readings; the charge curve itself
            // only makes sense while current is flowing.
            calibrationLearner.observeVoltage(sample)
            if (sample.plugged != 0) observeForCalibration(sample, reading)
        }
        val chargingSource = when {
            sample.plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> ChargingSource.WIRELESS
            sample.plugged and BatteryManager.BATTERY_PLUGGED_DOCK != 0 -> ChargingSource.DOCK
            sample.plugged != 0 -> ChargingSource.WIRED
            else -> null
        }
        val watts = reading.currentMaWatts(sample.voltageMillivolts)
        val closed = sessionTracker.onReading(
            atMs = sample.timestampMs,
            percent = reading.percent,
            direction = reading.direction,
            chargingSource = chargingSource,
            watts = watts,
            currentMa = reading.currentMa,
            volts = voltageVolts(sample)
        )
        if (closed != null) scope.launch { persist(closed) }
    }

    /** The reading's pack voltage in volts, or 0 when the phone did not report one. */
    private fun voltageVolts(sample: BatterySample): Double {
        val mv = sample.voltageMillivolts
        if (mv <= 0) return 0.0
        val volts = if (mv < 20) mv.toDouble() else mv / 1000.0
        return volts.takeIf { it in 2.5..5.5 } ?: 0.0
    }

    private fun smoothCurrent(sample: Int?): Int? {
        if (sample != null) {
            val magnitude = kotlin.math.abs(sample.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            if (magnitude > 0) {
                if (recentCurrentSamples.size >= plan.currentWindow) {
                    recentCurrentSamples.removeFirst()
                }
                recentCurrentSamples.addLast(magnitude)
            }
        }
        if (recentCurrentSamples.isEmpty()) return sample
        return recentCurrentSamples.average().toInt()
    }

    private suspend fun refresh(recheckLockscreen: Boolean = false) = mutex.withLock {
        if (!enabled) return@withLock
        // SystemUI drops keyguard islands at lock time when AOD is on; repost on wake if so.
        if (recheckLockscreen && lockscreenShownState != null && !lockscreenIslandAlive()) {
            lockscreenShownState = null
        }
        val state = currentState()
        if (!islandEnabled) {
            // Statistics only: withdraw the island once, keep sampling for the history.
            if (notificationPosted || shownState != null || lockscreenShownState != null) {
                shownState = null
                notificationPosted = false
                cancelIsland()
                cancelLockscreenIsland()
            }
            ensurePolling()
            return@withLock
        }
        if (state == null) {
            clear()
            return@withLock
        }
        ensurePolling()
        if (showLockscreenIsland(state)) return@withLock
        if (state != shownState || !notificationPosted) render(state)
    }

    /**
     * Polls only when the selected [ChargingPerformancePlan] asks for it, and only while that extra
     * work can change something: charging, or plugged in but draining (heavy load). With the
     * default [ChargingPerformancePlan.SYSTEM] plan this is a no-op, so the island costs exactly
     * what the plain broadcast-driven island costs.
     */
    private fun ensurePolling() {
        if (!plan.pollingEnabled) {
            pollJob?.cancel()
            pollJob = null
            return
        }
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (isActive) {
                delay(plan.pollIntervalMs.milliseconds)
                // Reacting to a load the charger cannot cover is the whole point of the faster
                // plans: keep reading while plugged in, not just while the status says "charging".
                if (!plan.adaptiveRefresh && !isActivelyCharging()) return@launch
                refresh()
            }
        }
    }

    /** True while plugged and either gaining charge or clearly losing it under load. */
    private fun isActivelyCharging(): Boolean {
        val state = lastLiveState
        if (state != null) return state.isCharging || state.isSupplyLimited
        // No state yet (first tick): fall back to the broadcast we have.
        val intent = lastBatteryIntent ?: return false
        return intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    private suspend fun render(state: ChargingState) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPosted = false
            setReportedActive(false)
            return
        }
        val data = translator.translate(
            state = state,
            config = preferences.getGlobalConfigSync(),
            theme = themeRepository.activeTheme.value,
            design = design
        )
        val notification = NotificationCompat.Builder(context, BridgeNotificationChannels.ACTIVE)
            .setSmallIcon(R.drawable.ic_charging_bolt)
            .setContentTitle(translator.title(state))
            .setContentText(translator.content(state, design.percentPrecision))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setDefaults(0)
            .setSound(null)
            .setVibrate(null)
            .addExtras(data.resources)
            .build()
        notification.extras.putString("miui.focus.param", data.jsonParam)
        if (notificationPosted) NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        else ShizukuManager.notifyInPlace(context, NOTIFICATION_ID, notification)
        shownState = state
        notificationPosted = true
        setReportedActive(true)
    }

    /** Returns true while the lock-screen island stands in for the regular one. */
    private suspend fun showLockscreenIsland(state: ChargingState): Boolean {
        if (!lockscreenEnabled || keyguardManager?.isKeyguardLocked != true) {
            cancelLockscreenIsland()
            return false
        }
        // Posting with the screen off leaves the pill hidden after wake: wait for SCREEN_ON.
        if (lockscreenShownState == null && powerManager?.isInteractive != true) return false
        if (state != lockscreenShownState) postLockscreenIsland(state)
        // With the regular island still posted SystemUI keeps it first in line and hides the
        // whole island on the keyguard, so withdraw it until unlock (USER_PRESENT reposts it).
        if (notificationPosted) {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
            notificationPosted = false
            shownState = null
        }
        setReportedActive(true)
        return true
    }

    private suspend fun postLockscreenIsland(state: ChargingState) {
        val data = translator.translate(
            state = state,
            config = preferences.getGlobalConfigSync(),
            theme = themeRepository.activeTheme.value,
            islandProperty = KEYGUARD_ISLAND_PROPERTY,
            design = design
        )
        val notification = NotificationCompat.Builder(context, BridgeNotificationChannels.ACTIVE)
            .setSmallIcon(R.drawable.ic_charging_bolt)
            .setContentTitle(translator.title(state))
            .setContentText(translator.content(state, design.percentPrecision))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addExtras(data.resources)
            .build()
        notification.extras.putString("miui.focus.param", data.jsonParam)
        NotificationManagerCompat.from(context).notify(LOCKSCREEN_NOTIFICATION_ID, notification)
        lockscreenShownState = state
    }

    private fun lockscreenIslandAlive(): Boolean = runCatching {
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .any { it.id == LOCKSCREEN_NOTIFICATION_ID }
    }.getOrDefault(false)

    private fun cancelLockscreenIsland() {
        if (lockscreenShownState == null) return
        NotificationManagerCompat.from(context).cancel(LOCKSCREEN_NOTIFICATION_ID)
        lockscreenShownState = null
    }

    private fun clear() {
        pollJob?.cancel()
        pollJob = null
        recentCurrentSamples.clear()
        shownState = null
        notificationPosted = false
        cancelIsland()
        cancelLockscreenIsland()
    }

    private fun cancelIsland() {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        setReportedActive(false)
    }

    private fun setReportedActive(active: Boolean) {
        if (reportedActive == active) return
        reportedActive = active
        onIslandActiveChanged(active)
    }

    companion object {
        /**
         * Last state the running listener published. The statistics screen reads it so it can
         * show live values without binding to the notification listener or polling the battery
         * from the UI process.
         */
        @Volatile
        var lastLiveState: ChargingState? = null
            private set

        /** How far the self-calibration has got, for the settings card. */
        @Volatile
        var lastCalibrationProgress: CalibrationProgress = CalibrationProgress.EMPTY
            private set

        /** Latest battery configuration the user confirmed, for the settings card. */
        var lastConfiguration: BatteryConfiguration = BatteryConfiguration.DEFAULT
            private set

        /**
         * Capacity actually measured from this device's own sessions, in mAh, or null until there
         * is enough evidence. The setup flow offers it instead of asking the user to guess.
         */
        @Volatile
        var lastMeasuredCapacityMah: Int? = null
            private set

        /**
         * What this phone's own discharge history says about how it is used. The setup flow reads
         * it to describe the user's habit from measurements instead of asking.
         */
        @Volatile
        var lastUsageInsight: UsageInsight = UsageInsight.EMPTY
            private set

        /**
         * The last raw values the phone reported, for the diagnostics panel. Kept as-is on
         * purpose: when a figure looks wrong, the useful evidence is what the kernel said, not
         * what the app made of it.
         */
        @Volatile
        var lastDeviceReadings: DeviceReadings = DeviceReadings()
            private set

        /** Set while a live controller is running so the settings screen can reset it. */
        @Volatile
        private var activeController: ChargingIslandController? = null

        /**
         * Forgets the learned curve immediately, in memory as well as on disk.
         *
         * Clearing the stored profile alone is not enough: the running controller keeps its
         * learner in RAM, so the card would keep showing the old coverage until the process
         * died — which is why "reset" used to look like it did nothing.
         */
        fun requestCalibrationReset() {
            activeController?.resetCalibration()
        }

        /** Reserved controller-owned ID; periodic orphan cleanup must leave this notification alone. */
        val NOTIFICATION_ID = ChargingTranslator.BUSINESS.hashCode()
        val LOCKSCREEN_NOTIFICATION_ID = (ChargingTranslator.BUSINESS + "_lockscreen").hashCode()
        private const val MAX_CURRENT_SAMPLES = 4

        /** Persist the learned curve roughly once a minute at a 1 Hz poll rate. */
        private const val PROFILE_WRITE_INTERVAL = 60

        /**
         * A capacity measurement is only published once the evidence behind it is decent; below
         * this the shown figure would move around more than it informs.
         */
        private const val MEASURED_CAPACITY_MIN_CONFIDENCE = 0.45

        private const val ACTION_QUICK_CHARGE_TYPE = "miui.intent.action.ACTION_QUICK_CHARGE_TYPE"
        private const val EXTRA_POWER_MAX = "miui.intent.extra.POWER_MAX"
        private const val EXTRA_QUICK_CHARGE_TYPE = "miui.intent.extra.quick_charge_type"
        private const val EXTRA_MAX_CHARGING_CURRENT = "max_charging_current"
        private const val EXTRA_MAX_CHARGING_VOLTAGE = "max_charging_voltage"
        private const val EXTRA_CHARGE_COUNTER = "charge_counter"

        @SuppressLint("PrivateApi")
        /**
         * The constants `PowerProfile` publishes: battery capacity and the average power draw of
         * the major components, in mW. Android vendors fill these in themselves, so they are the
         * phone's own statement about its power model — worth showing when a rate looks odd.
         */
        private fun readPowerProfileConstants(context: Context): List<Pair<String, Int>> = runCatching {
            val powerProfileClass = Class.forName("com.android.internal.os.PowerProfile")
            val profile = powerProfileClass.getConstructor(Context::class.java)
                .newInstance(context)
            POWER_PROFILE_KEYS.mapNotNull { key ->
                runCatching {
                    val method = powerProfileClass.getMethod("getAveragePower", String::class.java)
                    val value = method.invoke(profile, key) as? Double
                    value?.toInt()?.takeIf { it > 0 }?.let { key to it }
                }.getOrNull()
            }
        }.getOrDefault(emptyList())

        /** Component profiles worth surfacing; anything else would be noise. */
        private val POWER_PROFILE_KEYS = listOf(
            "cpu.active", "cpu.idle", "wifi.on", "wifi.active",
            "gps.on", "bluetooth.on", "screen.on", "radio.active", "radio.on"
        )

        private fun readDesignCapacityMah(context: Context): Int = runCatching {
            val powerProfileClass = Class.forName("com.android.internal.os.PowerProfile")
            val powerProfile = powerProfileClass.getConstructor(Context::class.java).newInstance(context)
            val capacity = powerProfileClass.getMethod("getBatteryCapacity").invoke(powerProfile) as? Double
            capacity?.toInt()?.takeIf { it in BatteryConfiguration.MIN_CAPACITY_MAH..BatteryConfiguration.MAX_CAPACITY_MAH } ?: 0
        }.getOrDefault(0)
    }
}

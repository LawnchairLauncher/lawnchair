/*
 * Copyright 2026, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package app.lawnchair.gestures

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.PagedView
import com.android.launcher3.Utilities
import kotlin.math.abs

/**
 * Converts deliberate motion while dragging into one workspace page change at a time.
 *
 * Gyroscope input detects angular-velocity flicks, while accelerometer input calibrates a
 * drag-start tilt baseline and rearms after the device returns near that baseline.
 */
class PanToMoveController(
    private val context: Context,
    private val pager: PagedView<*>,
) : SensorEventListener {

    private val preferences = PreferenceManager.getInstance(context)
    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val gyroscope = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var filteredRate = 0f
    private var baselineTilt: Float? = null
    private var tiltTriggered = false
    private var lastPageChangeMs = 0L

    /** Returns whether a motion sensor and manager are available for this controller. */
    val isSupported: Boolean
        get() = sensorManager != null && (gyroscope != null || accelerometer != null)

    /**
     * Resets motion state and registers the preferred sensor for the duration of a drag.
     *
     * A gyroscope is preferred; devices without one use the accelerometer fallback and calibrate
     * its neutral tilt from the first reading.
     */
    fun onDragStarted() {
        if (!preferences.panToMoveEnabled.get() || sensorManager == null) return

        filteredRate = 0f
        baselineTilt = null
        tiltTriggered = false
        lastPageChangeMs = 0L
        sensorManager.unregisterListener(this)

        val registered = gyroscope?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        } == true || accelerometer?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        } == true
        if (!registered) {
            Log.e("PanToMoveController", "Failed to register sensors")
        }
    }

    /** Unregisters motion updates so sensor callbacks do not outlive the drag. */
    fun onDragEnded() {
        sensorManager?.unregisterListener(this)
    }

    /**
     * Filters a screen-relative motion reading and pages left or right after crossing a
     * sensitivity-adjusted threshold, enforcing a cooldown and accelerometer rearm.
     */
    override fun onSensorChanged(event: SensorEvent) {
        if (!preferences.panToMoveEnabled.get()) {
            onDragEnded()
            return
        }

        val isGyroscope = event.sensor.type == Sensor.TYPE_GYROSCOPE
        val sensitivity = preferences.panToMoveSensitivity.get().coerceIn(0f, 1f)
        val reading = screenRelativeReading(event, isGyroscope) ?: return
        if (isGyroscope) {
            // Gyroscope values are angular velocity. A flick is brief, so use a responsive
            // filter rather than smoothing it over several sensor frames.
            filteredRate = FILTER_WEIGHT * filteredRate + (1f - FILTER_WEIGHT) * reading
        } else {
            // Accelerometer fallback for devices without a gyroscope. Calibrate the neutral
            // position at drag start, then detect a deliberate change in tilt.
            val tilt = reading / SensorManager.GRAVITY_EARTH
            if (baselineTilt == null) {
                baselineTilt = tilt
                filteredRate = 0f
                return
            }
            val tiltDelta = tilt - baselineTilt!!
            if (abs(tiltDelta) < TILT_REARM_THRESHOLD) {
                tiltTriggered = false
            }
            filteredRate = FILTER_WEIGHT * filteredRate + (1f - FILTER_WEIGHT) * tiltDelta
        }
        val threshold = thresholdForSensitivity(sensitivity, isGyroscope)
        if (abs(filteredRate) < threshold) return
        if (!isGyroscope && tiltTriggered) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastPageChangeMs < PAGE_CHANGE_COOLDOWN_MS) return

        // Use natural tilting
        val isRtl = Utilities.isRtl(context.resources)
        val moved = if (filteredRate > 0f) {
            if (isRtl) pager.scrollLeft() else pager.scrollRight()
        } else {
            if (isRtl) pager.scrollRight() else pager.scrollLeft()
        }
        if (moved) {
            lastPageChangeMs = now
            filteredRate = 0f
            if (!isGyroscope) tiltTriggered = true
        }
    }

    /** Accuracy changes do not alter the calibrated gesture state. */
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /**
     * Maps sensor axes into the current display orientation and returns the signed gesture axis.
     */
    private fun screenRelativeReading(event: SensorEvent, isGyroscope: Boolean): Float? {
        val x = event.values[0]
        val y = event.values[1]
        return when (pager.display?.rotation ?: return null) {
            Surface.ROTATION_90 -> if (isGyroscope) -x else -y
            Surface.ROTATION_180 -> if (isGyroscope) -y else x
            Surface.ROTATION_270 -> if (isGyroscope) x else y
            else -> if (isGyroscope) y else -x
        }
    }

    private companion object {
        const val FILTER_WEIGHT = 0.35f
        const val TILT_REARM_THRESHOLD = 0.1f
        const val PAGE_CHANGE_COOLDOWN_MS = 700L
    }
}

internal fun thresholdForSensitivity(sensitivity: Float, isGyroscope: Boolean): Float {
    val start = if (isGyroscope) 1.5f else 0.5f
    val end = if (isGyroscope) 0.35f else 0.2f
    return start + (end - start) * sensitivity.coerceIn(0f, 1f)
}

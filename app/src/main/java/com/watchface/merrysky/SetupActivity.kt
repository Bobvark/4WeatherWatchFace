package com.watchface.merrysky

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class SetupActivity : Activity() {

    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private lateinit var statusText: TextView
    private lateinit var refreshBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(36, 36, 36, 36)
        }

        val title = TextView(this).apply {
            text = "MerrySky NOAA"
            textSize = 16f
            gravity = Gravity.CENTER
        }

        statusText = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 18)
        }

        refreshBtn = Button(this).apply {
            text = "Grant GPS & Sync"
            setOnClickListener {
                if (hasLocationPermission()) {
                    syncNow()
                } else {
                    requestLocationPermission()
                }
            }
        }

        layout.addView(title)
        layout.addView(statusText)
        layout.addView(refreshBtn)
        setContentView(layout)

        WeatherSyncWorker.schedulePeriodic(applicationContext)
        updateUi()

        if (!hasLocationPermission()) {
            requestLocationPermission()
        } else if (WeatherStorage.loadSnapshot(this) == null) {
            syncNow()
        }
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        return fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED
    }

    private fun requestLocationPermission() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ),
            101
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && hasLocationPermission()) {
            syncNow()
        } else {
            updateUi()
        }
    }

    private fun syncNow() {
        statusText.text = "Fetching NOAA forecast..."
        refreshBtn.isEnabled = false
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                NoaaWeatherRepository(applicationContext).refresh()
            }
            refreshBtn.isEnabled = true
            res.onSuccess {
                androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
                    .create(
                        applicationContext,
                        android.content.ComponentName(applicationContext, NoaaBarComplicationService::class.java)
                    )
                    .requestUpdateAll()
                updateUi()
            }.onFailure { err ->
                statusText.text = "Error: ${err.message}"
            }
        }
    }

    private fun updateUi() {
        val snap = WeatherStorage.loadSnapshot(this)
        if (!hasLocationPermission()) {
            statusText.text = "GPS permission required for local NOAA forecast."
            refreshBtn.text = "Allow Location"
        } else if (snap != null) {
            val timeStr = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(snap.fetchedAtMillis))
            val loc = snap.locationLabel.ifBlank { "NOAA Grid" }
            statusText.text = "$loc\n${snap.currentTempF}°F · ${snap.currentCondition}\nUpdated $timeStr"
            refreshBtn.text = "Refresh Now"
        } else {
            statusText.text = WeatherStorage.loadError(this) ?: "Ready to sync NOAA"
            refreshBtn.text = "Refresh Now"
        }
    }
}

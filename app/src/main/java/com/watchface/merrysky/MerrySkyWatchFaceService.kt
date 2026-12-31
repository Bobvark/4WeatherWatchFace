package com.watchface.merrysky

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.BatteryManager
import android.provider.AlarmClock
import android.view.SurfaceHolder
import androidx.wear.watchface.CanvasType
import androidx.wear.watchface.ComplicationSlotsManager
import androidx.wear.watchface.DrawMode
import androidx.wear.watchface.Renderer
import androidx.wear.watchface.TapType
import androidx.wear.watchface.WatchFace
import androidx.wear.watchface.WatchFaceService
import androidx.wear.watchface.WatchFaceType
import androidx.wear.watchface.WatchState
import androidx.wear.watchface.style.CurrentUserStyleRepository
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class MerrySkyWatchFaceService : WatchFaceService() {

    override suspend fun createWatchFace(
        surfaceHolder: SurfaceHolder,
        watchState: WatchState,
        complicationSlotsManager: ComplicationSlotsManager,
        currentUserStyleRepository: CurrentUserStyleRepository
    ): WatchFace {
        WeatherSyncWorker.schedulePeriodic(applicationContext)
        if (WeatherStorage.loadSnapshot(applicationContext) == null) {
            WeatherSyncWorker.triggerImmediate(applicationContext)
        }

        val renderer = MerrySkyRenderer(
            context = applicationContext,
            surfaceHolder = surfaceHolder,
            watchState = watchState,
            currentUserStyleRepository = currentUserStyleRepository
        )

        return WatchFace(WatchFaceType.DIGITAL, renderer).apply {
            setTapListener(object : WatchFace.TapListener {
                override fun onTapEvent(
                    tapType: Int,
                    tapEvent: androidx.wear.watchface.TapEvent,
                    complicationSlot: androidx.wear.watchface.ComplicationSlot?
                ) {
                    if (tapType == TapType.UP) {
                        renderer.handleTap(tapEvent.xPos.toFloat(), tapEvent.yPos.toFloat())
                    }
                }
            })
        }
    }
}

private class MerrySkyRenderer(
    private val context: Context,
    surfaceHolder: SurfaceHolder,
    watchState: WatchState,
    currentUserStyleRepository: CurrentUserStyleRepository
) : Renderer.CanvasRenderer2<MerrySkyRenderer.SharedAssets>(
    surfaceHolder = surfaceHolder,
    currentUserStyleRepository = currentUserStyleRepository,
    watchState = watchState,
    canvasType = CanvasType.HARDWARE,
    interactiveDrawModeUpdateDelayMillis = 16L,
    clearWithBackgroundTintBeforeRenderingHighlightLayer = false
) {
    class SharedAssets : Renderer.SharedAssets {
        override fun onDestroy() {}
    }

    override suspend fun createSharedAssets(): SharedAssets = SharedAssets()

    private var weatherHitRect = RectF()
    private var alarmHitRect = RectF()

    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#93C5FD")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        letterSpacing = 0.12f
    }

    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }

    private val headerLeftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val headerRightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A1A1AA")
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A1A1AA")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private val tempTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E4E4E7")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val barSegPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val barBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(40, 255, 255, 255)
        strokeWidth = 1.5f
    }

    private val precipFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(72, 255, 255, 255)
    }

    private val precipLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(215, 255, 255, 255)
        strokeWidth = 2.2f
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val precipPctPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setShadowLayer(3f, 0f, 1f, Color.argb(180, 0, 0, 0))
    }

    private val alarmPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(32, 255, 255, 255)
    }

    private val alarmTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E4E4E7")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val battTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#27272A")
        strokeCap = Paint.Cap.ROUND
    }

    private val battFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val dateFormatter = DateTimeFormatter.ofPattern("EEE · MMM d", Locale.US)
    private val alarmTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    fun handleTap(x: Float, y: Float) {
        if (weatherHitRect.contains(x, y)) {
            val repo = NoaaWeatherRepository(context)
            if (!repo.hasLocationPermission()) {
                context.startActivity(
                    Intent(context, SetupActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } else {
                WeatherSyncWorker.triggerImmediate(context)
                invalidate()
            }
            return
        }

        if (alarmHitRect.contains(x, y)) {
            val showAlarms = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val fallback = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(showAlarms)
            } catch (_: Exception) {
                runCatching { context.startActivity(fallback) }
            }
        }
    }

    override fun render(
        canvas: Canvas,
        bounds: Rect,
        zonedDateTime: ZonedDateTime,
        sharedAssets: SharedAssets
    ) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val cx = bounds.exactCenterX()
        val isAmbient = renderParameters.drawMode == DrawMode.AMBIENT

        canvas.drawColor(Color.BLACK)

        // 1. Top: Day & Date
        datePaint.textSize = w * 0.043f
        datePaint.alpha = if (isAmbient) 150 else 255
        val dateStr = zonedDateTime.format(dateFormatter).uppercase(Locale.US)
        canvas.drawText(dateStr, cx, h * 0.145f, datePaint)

        // 2. Upper-Middle: Large 12-hour digital time (no AM/PM)
        timePaint.textSize = w * 0.255f
        timePaint.alpha = if (isAmbient) 170 else 255
        val hour12 = (zonedDateTime.hour % 12).let { if (it == 0) 12 else it }
        val timeStr = String.format(Locale.US, "%d:%02d", hour12, zonedDateTime.minute)
        canvas.drawText(timeStr, cx, h * 0.395f, timePaint)

        // 3. Lower-Middle: MerrySky-style 24h NOAA Weather Bar
        val barWidth = w * 0.72f
        val barLeft = cx - barWidth / 2f
        val barRight = cx + barWidth / 2f
        val barTop = h * 0.56f
        val barHeight = h * 0.068f
        val barBottom = barTop + barHeight

        weatherHitRect.set(barLeft - w * 0.04f, h * 0.44f, barRight + w * 0.04f, h * 0.74f)

        val snapshot = WeatherStorage.loadSnapshot(context)
        val nowMs = zonedDateTime.toInstant().toEpochMilli()
        val activeHours = snapshot?.active24Hours(nowMs).orEmpty()

        headerLeftPaint.textSize = w * 0.040f
        headerRightPaint.textSize = w * 0.036f
        headerLeftPaint.alpha = if (isAmbient) 150 else 255
        headerRightPaint.alpha = if (isAmbient) 120 else 255

        if (snapshot != null && activeHours.isNotEmpty()) {
            val currentText = "${snapshot.currentTempF}°F  ${snapshot.currentCondition}"
            val hlText = "H:${snapshot.highF}° L:${snapshot.lowF}°"
            canvas.drawText(currentText, barLeft, h * 0.495f, headerLeftPaint)
            canvas.drawText(hlText, barRight, h * 0.495f, headerRightPaint)
        } else {
            val err = WeatherStorage.loadError(context) ?: "Tap to set NOAA GPS"
            canvas.drawText(err, barLeft, h * 0.495f, headerLeftPaint)
        }

        // Time ticks ON TOP of the bar
        tickPaint.textSize = w * 0.034f
        tickPaint.alpha = if (isAmbient) 120 else 255
        val tickIndices = listOf(0, 6, 12, 18, 23)
        tickIndices.forEachIndexed { idx, hourOffset ->
            val x = if (idx == tickIndices.lastIndex) {
                barRight - w * 0.025f
            } else if (idx == 0) {
                barLeft + w * 0.03f
            } else {
                barLeft + (hourOffset / 23f) * barWidth
            }
            val label = if (hourOffset == 0) {
                "Now"
            } else {
                val t = zonedDateTime.plusHours(hourOffset.toLong())
                val h12 = (t.hour % 12).let { if (it == 0) 12 else it }
                val suffix = if (t.hour < 12) "a" else "p"
                "$h12$suffix"
            }
            canvas.drawText(label, x, barTop - h * 0.015f, tickPaint)
        }

        // 24h Bar background & segments
        val barRect = RectF(barLeft, barTop, barRight, barBottom)
        val cornerRadius = barHeight * 0.32f
        canvas.save()
        val clipPath = Path().apply {
            addRoundRect(barRect, cornerRadius, cornerRadius, Path.Direction.CW)
        }
        canvas.clipPath(clipPath)

        if (activeHours.isNotEmpty()) {
            val count = activeHours.size
            val segW = barWidth / count.toFloat()
            activeHours.forEachIndexed { i, hour ->
                barSegPaint.color = hour.condition.colorHex
                barSegPaint.alpha = if (isAmbient) 90 else 255
                val l = barLeft + i * segW
                canvas.drawRect(l, barTop, l + segW + 0.5f, barBottom, barSegPaint)
            }

            // White precipitation % curve inside the bar
            val areaPath = Path()
            val linePath = Path()
            activeHours.forEachIndexed { i, hour ->
                val x = barLeft + (i + 0.5f) * segW
                val y = barBottom - (hour.precipPct / 100f) * (barHeight * 0.88f)
                if (i == 0) {
                    areaPath.moveTo(barLeft, barBottom)
                    areaPath.lineTo(x, y)
                    linePath.moveTo(x, y)
                } else {
                    areaPath.lineTo(x, y)
                    linePath.lineTo(x, y)
                }
            }
            areaPath.lineTo(barRight, barBottom)
            areaPath.close()

            precipFillPaint.alpha = if (isAmbient) 35 else 72
            precipLinePaint.alpha = if (isAmbient) 110 else 220
            canvas.drawPath(areaPath, precipFillPaint)
            canvas.drawPath(linePath, precipLinePaint)

            // Peak % labels inside each 6-hour quadrant when >= 20%
            if (!isAmbient) {
                precipPctPaint.textSize = w * 0.032f
                val quadWidth = barWidth / 4f
                for (q in 0 until 4) {
                    val startIdx = (q * count) / 4
                    val endIdx = ((q + 1) * count) / 4
                    val peak = activeHours.subList(startIdx, endIdx).maxOfOrNull { it.precipPct } ?: 0
                    if (peak >= 20) {
                        val qx = barLeft + (q + 0.5f) * quadWidth
                        val qy = barTop + barHeight * 0.68f
                        canvas.drawText("$peak%", qx, qy, precipPctPaint)
                    }
                }
            }
        } else {
            barSegPaint.color = Color.parseColor("#18181B")
            canvas.drawRect(barRect, barSegPaint)
        }
        canvas.restore()
        canvas.drawRoundRect(barRect, cornerRadius, cornerRadius, barBorderPaint)

        // Temp ticks BELOW the bar
        if (activeHours.isNotEmpty()) {
            tempTickPaint.textSize = w * 0.035f
            tempTickPaint.alpha = if (isAmbient) 130 else 255
            tickIndices.forEachIndexed { idx, hourOffset ->
                val dataIdx = hourOffset.coerceAtMost(activeHours.lastIndex)
                val x = if (idx == tickIndices.lastIndex) {
                    barRight - w * 0.025f
                } else if (idx == 0) {
                    barLeft + w * 0.03f
                } else {
                    barLeft + (hourOffset / 23f) * barWidth
                }
                canvas.drawText("${activeHours[dataIdx].tempF}°", x, barBottom + h * 0.052f, tempTickPaint)
            }
        }

        // 4. Alarm Clock Shortcut (above battery bar)
        val nextAlarmLabel = getNextAlarmText(zonedDateTime.zone)
        alarmTextPaint.textSize = w * 0.036f
        alarmTextPaint.alpha = if (isAmbient) 130 else 240
        val alarmStr = "⏰ $nextAlarmLabel"
        val textW = alarmTextPaint.measureText(alarmStr)
        val pillW = textW + w * 0.08f
        val pillH = h * 0.068f
        val pillCy = h * 0.815f
        alarmHitRect.set(cx - pillW / 2f, pillCy - pillH / 2f, cx + pillW / 2f, pillCy + pillH / 2f)
        if (!isAmbient) {
            canvas.drawRoundRect(alarmHitRect, pillH / 2f, pillH / 2f, alarmPillPaint)
        }
        val fm = alarmTextPaint.fontMetrics
        val textBaseline = pillCy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(alarmStr, cx, textBaseline, alarmTextPaint)

        // 5. Bottom: 1/4 Circular Battery Gauge (no % text, drains left-to-right)
        val battPct = getBatteryPercent()
        val strokeW = w * 0.024f
        battTrackPaint.strokeWidth = strokeW
        battFillPaint.strokeWidth = strokeW
        battFillPaint.color = when {
            isAmbient -> Color.parseColor("#52525B")
            battPct <= 20 -> Color.parseColor("#F87171")
            battPct <= 40 -> Color.parseColor("#FBBF24")
            else -> Color.parseColor("#4ADE80")
        }

        val inset = w * 0.048f
        val arcOval = RectF(inset, inset, w - inset, h - inset)
        // 45° to 135° is the bottom 90° (1/4 circle). Drawing from 45° with positive sweep
        // anchors the right end at 45° and shrinks from the left as battery drains!
        canvas.drawArc(arcOval, 45f, 90f, false, battTrackPaint)
        val sweep = 90f * (battPct / 100f).coerceIn(0f, 1f)
        if (sweep > 0.5f) {
            canvas.drawArc(arcOval, 45f, sweep, false, battFillPaint)
        }
    }

    override fun renderHighlightLayer(
        canvas: Canvas,
        bounds: Rect,
        zonedDateTime: ZonedDateTime,
        sharedAssets: SharedAssets
    ) {
        // Not used
    }

    private fun getNextAlarmText(zoneId: ZoneId): String {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return "Alarms"
        val info = am.nextAlarmClock ?: return "No alarm"
        val dt = Instant.ofEpochMilli(info.triggerTime).atZone(zoneId)
        return dt.format(alarmTimeFormatter)
    }

    private fun getBatteryPercent(): Int {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val prop = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        if (prop in 0..100) return prop

        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else 100
    }
}

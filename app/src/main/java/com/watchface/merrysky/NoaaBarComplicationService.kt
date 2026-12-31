package com.watchface.merrysky

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PhotoImageComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.SmallImage
import androidx.wear.watchface.complications.data.SmallImageComplicationData
import androidx.wear.watchface.complications.data.SmallImageType
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import java.time.ZonedDateTime

class NoaaBarComplicationService : SuspendingComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        val bmp = renderWeatherBarBitmap(sampleSnapshot())
        val desc = PlainComplicationText.Builder("NOAA 24h Weather").build()
        return when (type) {
            ComplicationType.PHOTO_IMAGE -> PhotoImageComplicationData.Builder(
                photoImage = Icon.createWithBitmap(bmp),
                contentDescription = desc
            ).build()
            ComplicationType.SMALL_IMAGE -> SmallImageComplicationData.Builder(
                smallImage = SmallImage.Builder(Icon.createWithBitmap(bmp), SmallImageType.PHOTO).build(),
                contentDescription = desc
            ).build()
            else -> null
        }
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData {
        if (request.complicationType != ComplicationType.PHOTO_IMAGE &&
            request.complicationType != ComplicationType.SMALL_IMAGE
        ) {
            return NoDataComplicationData()
        }

        WeatherSyncWorker.schedulePeriodic(applicationContext)
        val repo = NoaaWeatherRepository(applicationContext)
        var snapshot = WeatherStorage.loadSnapshot(applicationContext)
        if (snapshot == null && repo.hasLocationPermission()) {
            snapshot = repo.refresh().getOrNull()
        }

        val bmp = renderWeatherBarBitmap(snapshot)
        val tapIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val desc = PlainComplicationText.Builder("NOAA 24h Weather").build()

        return if (request.complicationType == ComplicationType.SMALL_IMAGE) {
            SmallImageComplicationData.Builder(
                smallImage = SmallImage.Builder(Icon.createWithBitmap(bmp), SmallImageType.PHOTO).build(),
                contentDescription = desc
            ).setTapAction(tapIntent).build()
        } else {
            PhotoImageComplicationData.Builder(
                photoImage = Icon.createWithBitmap(bmp),
                contentDescription = desc
            ).setTapAction(tapIntent).build()
        }
    }

    private fun renderWeatherBarBitmap(snapshot: WeatherSnapshot?): Bitmap {
        val w = 390f
        val h = 176f
        val bmp = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.TRANSPARENT)

        val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E4E4E7")
            textSize = 32f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val tempPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 38f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val msgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 26f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val segPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(65, 255, 255, 255)
            strokeWidth = 2f
        }
        val precipFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(72, 255, 255, 255)
        }
        val precipLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(235, 255, 255, 255)
            strokeWidth = 3.5f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val pctPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 22f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            setShadowLayer(4f, 0f, 1.5f, Color.argb(210, 0, 0, 0))
        }

        val now = ZonedDateTime.now()
        val nowMs = now.toInstant().toEpochMilli()
        val activeHours = snapshot?.active24Hours(nowMs).orEmpty()

        val barLeft = 10f
        val barRight = w - 10f
        val barWidth = barRight - barLeft
        val barTop = 44f
        val barHeight = 72f
        val barBottom = barTop + barHeight

        val tickIndices = listOf(0, 5, 10, 15, 19, 23)
        if (activeHours.isNotEmpty()) {
            tickIndices.forEachIndexed { idx, offset ->
                val x = when (idx) {
                    0 -> barLeft + 20f
                    tickIndices.lastIndex -> barRight - 24f
                    else -> barLeft + (offset / 23f) * barWidth
                }
                val label = if (offset == 0) {
                    "▼"
                } else {
                    val t = now.plusHours(offset.toLong())
                    val h12 = (t.hour % 12).let { if (it == 0) 12 else it }
                    val suf = if (t.hour < 12) "a" else "p"
                    "$h12$suf"
                }
                canvas.drawText(label, x, barTop - 6f, tickPaint)
            }
        } else {
            val msg = WeatherStorage.loadError(applicationContext) ?: "Tap to set NOAA GPS"
            canvas.drawText(msg, w / 2f, barTop - 10f, msgPaint)
        }

        val barRect = RectF(barLeft, barTop, barRight, barBottom)
        val radius = 14f
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(barRect, radius, radius, Path.Direction.CW) })

        if (activeHours.isNotEmpty()) {
            val count = activeHours.size
            val segW = barWidth / count.toFloat()
            activeHours.forEachIndexed { i, hr ->
                segPaint.color = hr.condition.colorHex
                val l = barLeft + i * segW
                canvas.drawRect(l, barTop, l + segW + 0.5f, barBottom, segPaint)
            }

            val areaPath = Path()
            val linePath = Path()
            activeHours.forEachIndexed { i, hr ->
                val x = barLeft + (i + 0.5f) * segW
                val y = barBottom - (hr.precipPct / 100f) * (barHeight * 0.88f)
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
            canvas.drawPath(areaPath, precipFill)
            canvas.drawPath(linePath, precipLine)

            val quadW = barWidth / 4f
            for (q in 0 until 4) {
                val start = (q * count) / 4
                val end = ((q + 1) * count) / 4
                val peak = activeHours.subList(start, end).maxOfOrNull { it.precipPct } ?: 0
                if (peak >= 20) {
                    canvas.drawText("$peak%", barLeft + (q + 0.5f) * quadW, barTop + barHeight * 0.68f, pctPaint)
                }
            }
        } else {
            segPaint.color = Color.parseColor("#18181B")
            canvas.drawRect(barRect, segPaint)
        }
        canvas.restore()
        canvas.drawRoundRect(barRect, radius, radius, borderPaint)

        if (activeHours.isNotEmpty()) {
            tickIndices.forEachIndexed { idx, offset ->
                val dIdx = offset.coerceAtMost(activeHours.lastIndex)
                val x = when (idx) {
                    0 -> barLeft + 24f
                    tickIndices.lastIndex -> barRight - 24f
                    else -> barLeft + (offset / 23f) * barWidth
                }
                canvas.drawText("${activeHours[dIdx].tempF}°", x, barBottom + 40f, tempPaint)
            }
        }

        return bmp
    }

    private fun sampleSnapshot(): WeatherSnapshot {
        val now = System.currentTimeMillis()
        val hrs = (0 until 24).map { i ->
            val sky = when (i) {
                in 7..10 -> SkyCondition.RAIN
                in 5..6, 11 -> SkyCondition.CLOUDY
                in 3..4, in 12..13 -> SkyCondition.PARTLY_CLOUDY
                else -> SkyCondition.CLEAR
            }
            val pct = when (i) {
                7 -> 65; 8 -> 80; 9 -> 75; 10 -> 55; else -> 5
            }
            HourlyForecast(now + i * 3_600_000L, 42 - (i % 6), pct, sky, "Clear")
        }
        return WeatherSnapshot(now, "Local", 42, "Clear", SkyCondition.CLEAR, 46, 31, hrs)
    }
}

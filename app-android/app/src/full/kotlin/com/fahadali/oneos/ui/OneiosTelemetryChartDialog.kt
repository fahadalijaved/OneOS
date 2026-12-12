package com.fahadali.oneos.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.OneiosTelemetryCharts
import kotlin.math.ceil
import kotlin.math.floor

internal object OneiosTelemetryChartDialog {
    fun show(a: EdgeToEdgeActivity) {
        val charts = OneiosTelemetry.charts(a)
        val versions = OneiosTelemetry.comparison(a)
        val builder = AlertDialog.Builder(a)
            .setTitle(R.string.oneios_telemetry_charts)
            .setPositiveButton(android.R.string.ok, null)
        if (versions.isNotEmpty()) {
            builder.setNeutralButton(R.string.oneios_telemetry_compare) { _, _ -> compare(a, versions) }
        }
        if (charts == null) {
            builder.setMessage(R.string.oneios_telemetry_charts_empty).show()
            return
        }
        val body = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 20), dp(a, 8), dp(a, 20), dp(a, 12))
        }
        body.addView(TextView(a).apply {
            text = a.getString(R.string.oneios_telemetry_charts_intro, charts.durationSeconds)
        })
        fun chart(label: Int, data: List<OneiosTelemetryCharts.Sample>) {
            val values = data.mapNotNull { it.value }
            if (values.isEmpty()) return
            val low = values.min()
            val high = values.max()
            body.addView(TextView(a).apply {
                setText(label)
                setPadding(0, dp(a, 14), 0, 0)
            })
            body.addView(TextView(a).apply {
                text = a.getString(R.string.oneios_telemetry_chart_range, low, high)
            })
            body.addView(Plot(a, charts.durationSeconds, data, floor(low) - 1, ceil(high) + 1),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(a, 116)))
        }
        chart(R.string.oneios_telemetry_chart_fps, charts.fps)
        chart(R.string.oneios_telemetry_chart_soc, charts.soc)
        chart(R.string.oneios_telemetry_chart_case, charts.case)
        chart(R.string.oneios_telemetry_chart_battery, charts.battery)
        builder.setView(ScrollView(a).apply { addView(body) }).show()
    }

    private fun compare(a: EdgeToEdgeActivity, results: List<OneiosTelemetryCharts.Summary>) {
        fun value(v: Double?, label: Int) = if (v == null) a.getString(R.string.oneios_telemetry_compare_missing) else a.getString(label, v)
        val body = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 20), dp(a, 8), dp(a, 20), dp(a, 12))
        }
        body.addView(TextView(a).apply { setText(R.string.oneios_telemetry_compare_intro) })
        results.groupBy { it.version }.forEach { (version, sessions) ->
            val avg = sessions.mapNotNull { it.fps }.takeIf { it.isNotEmpty() }?.average()
            val temp = R.string.oneios_telemetry_compare_temp
            body.addView(TextView(a).apply {
                setPadding(0, dp(a, 14), 0, 0)
                text = a.getString(R.string.oneios_telemetry_compare_row, version, sessions.size,
                    value(avg, R.string.oneios_telemetry_compare_fps),
                    value(sessions.mapNotNull { it.socC }.maxOrNull(), temp),
                    value(sessions.mapNotNull { it.caseC }.maxOrNull(), temp),
                    value(sessions.mapNotNull { it.batteryC }.maxOrNull(), temp))
            })
        }
        AlertDialog.Builder(a).setTitle(R.string.oneios_telemetry_compare)
            .setView(ScrollView(a).apply { addView(body) })
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun dp(ctx: Context, value: Int): Int = (value * ctx.resources.displayMetrics.density).toInt()

    private class Plot(
        ctx: Context,
        private val duration: Long,
        private val points: List<OneiosTelemetryCharts.Sample>,
        private val low: Double,
        private val high: Double,
    ) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val density = resources.displayMetrics.density
        private val textDensity = resources.displayMetrics.scaledDensity
        private val foreground = TextView(ctx).currentTextColor

        init {
            // Both the title and the numeric range are available to accessibility services as ordinary text.
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val left = 32 * density
            val top = 11 * density
            val right = width - 10 * density
            val bottom = height - 23 * density
            if (right <= left || bottom <= top) return
            paint.color = foreground
            paint.style = Paint.Style.FILL
            paint.textSize = 10 * textDensity
            paint.textAlign = Paint.Align.RIGHT
            listOf(high, (low + high) / 2, low).forEachIndexed { i, tick ->
                val y = top + (bottom - top) * i / 2f
                paint.alpha = 47
                canvas.drawLine(left, y, right, y, paint)
                paint.alpha = 255
                canvas.drawText(tick.toInt().toString(), left - 4 * density, y + 3 * density, paint)
            }
            paint.textAlign = Paint.Align.LEFT
            canvas.drawText("0", left, bottom + 16 * density, paint)
            paint.textAlign = Paint.Align.RIGHT
            canvas.drawText(duration.toString(), right, bottom + 16 * density, paint)

            fun x(t: Long) = left + (right - left) * (t.toDouble() / duration).toFloat()
            fun y(v: Double) = bottom - (bottom - top) * ((v - low) / (high - low)).toFloat()
            path.reset()
            var started = false
            points.forEach { p ->
                val v = p.value
                if (v == null) {
                    started = false
                } else {
                    if (started) path.lineTo(x(p.seconds), y(v)) else path.moveTo(x(p.seconds), y(v))
                    started = true
                }
            }
            paint.strokeWidth = 1.8f * density
            paint.strokeCap = Paint.Cap.ROUND
            paint.style = Paint.Style.STROKE
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.FILL
            points.forEach { p -> p.value?.let { canvas.drawCircle(x(p.seconds), y(it), 1.6f * density, paint) } }
        }
    }
}

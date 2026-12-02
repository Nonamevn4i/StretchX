package com.vstretch.app.network.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import com.vstretch.app.Ui

/**
 * Biểu đồ đường nhẹ cho ping/jitter. NaN = không có mẫu (đoạn đứt; với [markGaps] được đánh dấu đỏ là lần đo thất bại).
 * Chỉ vẽ lại khi được gọi [set]; số điểm do Engine giới hạn (<=120 trực tiếp, <=120 trong lịch sử).
 */
class NetworkChartView(c: Context) : View(c) {
    private val d = c.resources.displayMetrics.density
    private var data = FloatArray(0)
    private var color = Ui.PINK
    private var unit = "ms"
    private var warn: Float? = null
    private var markGaps = true
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val grid = Paint().apply { color = Ui.LINE; strokeWidth = 1f * d }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.DIM; textSize = 10f * d }
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.WARN; strokeWidth = 1f * d; style = Paint.Style.STROKE; pathEffect = android.graphics.DashPathEffect(floatArrayOf(6f * d, 4f * d), 0f) }
    private val bad = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.ERR; style = Paint.Style.FILL }
    private val path = Path()

    fun set(values: FloatArray, color: Int, unit: String, warnAt: Float? = null, markGaps: Boolean = true) {
        this.data = values; this.color = color; this.unit = unit; this.warn = warnAt; this.markGaps = markGaps
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(resolveSize((240 * d).toInt(), w), (120 * d).toInt())
    }

    override fun onDraw(cv: Canvas) {
        val padL = 38f * d; val padR = 8f * d; val padT = 8f * d; val padB = 14f * d
        val w = width - padL - padR; val h = height - padT - padB
        if (w <= 0 || h <= 0) return
        val valid = data.filter { !it.isNaN() }
        if (data.size < 2 || valid.isEmpty()) {
            txt.textAlign = Paint.Align.CENTER
            cv.drawText("Chưa có dữ liệu", width / 2f, height / 2f, txt)
            txt.textAlign = Paint.Align.LEFT
            return
        }
        var top = (valid.max() * 1.2f).coerceAtLeast(10f)
        warn?.let { if (it * 1.1f > top) top = it * 1.1f }
        for (i in 0..2) {
            val y = padT + h * i / 2f
            cv.drawLine(padL, y, width - padR, y, grid)
            val label = String.format(java.util.Locale.US, "%.0f", top * (2 - i) / 2f)
            cv.drawText(label, 2f * d, y + 3f * d, txt)
        }
        cv.drawText(unit, 2f * d, height - 2f * d, txt)
        warn?.let { val y = padT + h * (1f - it / top); cv.drawLine(padL, y, width - padR, y, dash) }
        val step = if (data.size > 1) w / (data.size - 1) else w
        line.color = color
        path.reset()
        var pen = false
        for (i in data.indices) {
            val v = data[i]
            val x = padL + step * i
            if (v.isNaN()) {
                pen = false
                if (markGaps) cv.drawCircle(x, padT + h, 2.5f * d, bad)
            } else {
                val y = padT + h * (1f - v / top)
                if (!pen) { path.moveTo(x, y); pen = true } else path.lineTo(x, y)
            }
        }
        cv.drawPath(path, line)
    }
}

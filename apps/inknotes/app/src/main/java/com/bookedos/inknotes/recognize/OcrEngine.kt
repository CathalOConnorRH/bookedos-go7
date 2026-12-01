// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.recognize

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.bookedos.inknotes.ink.Stroke
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One line of handwriting to text, entirely on this device, with open-source parts only (2026-11-14: "replace ML
 * Kit with open source", after a survey of open handwriting recognizers).
 *
 * The model is PaddlePaddle's PP-OCRv6_medium_rec (Apache-2.0), shipped unchanged in assets/hwr with its character list,
 * licence and notice, and run by ONNX Runtime (MIT). It reads a picture of one line, so the line's strokes are drawn first:
 * black on white, 48 px high (the model's input height), anti-aliased, drawn at four times that and halved twice. Its output is
 * one probability row per column slice over 18,710 symbols (CTC: 0 is the blank, then the character list, then a space);
 * every symbol that is not Latin text is masked out before the best one is taken, so a loose letter cannot come back as a
 * Chinese character or a full-width look-alike, and repeats and blanks are collapsed as CTC requires.
 */
internal class OcrEngine(context: Context) : LineReader {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private val symbols: List<String>       // 0 = blank, 1..n = the character list, n + 1 = space
    private val allowed: BooleanArray

    init {
        val model = context.assets.open(MODEL).use { it.readBytes() }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(THREADS)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(model, opts)
        inputName = session.inputNames.first()
        val dict = context.assets.open(DICT).bufferedReader(Charsets.UTF_8).use { r -> r.readLines() }
        symbols = listOf("") + dict + listOf(" ")
        allowed = BooleanArray(symbols.size) { i -> i == 0 || isLatinText(symbols[i]) }
    }

    /** The text of one line of [strokes], or "" when there is no ink to read. */
    override fun readLine(strokes: List<Stroke>): String {
        val img = render(strokes) ?: return ""
        val w = img.width
        val px = IntArray(w * HEIGHT)
        img.getPixels(px, 0, w, 0, 0, w, HEIGHT)
        img.recycle()
        val plane = w * HEIGHT
        val data = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val v = (Color.red(px[i]) / 255f - 0.5f) / 0.5f     // grey: the three channels are the same
            data[i] = v; data[plane + i] = v; data[2 * plane + i] = v
        }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), longArrayOf(1, 3, HEIGHT.toLong(), w.toLong())).use { input ->
            session.run(mapOf(inputName to input)).use { out ->
                @Suppress("UNCHECKED_CAST")
                val probs = (out[0].value as Array<Array<FloatArray>>)[0]
                return decode(probs, allowed, symbols)
            }
        }
    }

    override fun close() { session.close() }

    companion object {
        const val MODEL = "hwr/pp-ocrv6-medium-rec.onnx"
        const val DICT = "hwr/ppocrv6-dict.txt"
        private const val HEIGHT = 48
        private const val THREADS = 4
        private const val SUPERSAMPLE = 4      // a power of two: brought down by halving, so every pixel counts
        /**
         * How the line is drawn, tuned on real Go 7 ink (2026-11-14; scratchpad sweep over pen, margin and stretch, the
         * two lines of a real page plus 40 slanted, squeezed and jittered copies): a thin pen, a quarter of the ink's
         * height as margin, and the line drawn three times wider than written. The model learned on print, and
         * handwriting is far narrower per letter; unstretched, "Hello" read as "Hedo", stretched it reads as written.
         * Exact lines on the copies: 31 of 40 with these settings, 9 of 40 at pen 3, margin 0.12, no stretch.
         */
        private const val PEN_PX = 1.5f
        private const val MARGIN = 0.25f
        private const val STRETCH = 3.0f
        private const val MAX_WIDTH = 3200

        /**
         * The line drawn as the model wants it: black ink on white, [HEIGHT] px high, aspect kept. Null for no ink.
         * Kept apart from the model so it can be checked on its own.
         */
        fun render(strokes: List<Stroke>): Bitmap? {
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            var n = 0
            for (s in strokes) for (i in 0 until s.pointCount) {
                val x = s.x(i); val y = s.y(i)
                if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y; n++
            }
            if (n == 0) return null
            val inkH = max(maxY - minY, 8f)
            val pad = inkH * MARGIN
            val boxH = inkH + 2 * pad
            val boxW = (maxX - minX) + 2 * pad
            val scale = HEIGHT * SUPERSAMPLE / boxH
            var bigW = max(16 * SUPERSAMPLE, ceil(boxW * scale * STRETCH).toInt())
            bigW = minOf(bigW, MAX_WIDTH * SUPERSAMPLE)
            val big = Bitmap.createBitmap(bigW, HEIGHT * SUPERSAMPLE, Bitmap.Config.ARGB_8888)
            val c = Canvas(big)
            c.drawColor(Color.WHITE)
            val sx = minOf(scale * STRETCH, bigW / boxW)  // only a line wider than MAX_WIDTH is squeezed
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK; style = Paint.Style.STROKE
                strokeWidth = PEN_PX * SUPERSAMPLE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            }
            val dot = Paint(paint).apply { style = Paint.Style.FILL }
            for (s in strokes) {
                if (s.pointCount == 0) continue
                val x0 = (s.x(0) - minX + pad) * sx; val y0 = (s.y(0) - minY + pad) * scale
                if (s.pointCount == 1) { c.drawCircle(x0, y0, PEN_PX * SUPERSAMPLE / 2, dot); continue }
                val p = Path().apply { moveTo(x0, y0) }
                for (i in 1 until s.pointCount) p.lineTo((s.x(i) - minX + pad) * sx, (s.y(i) - minY + pad) * scale)
                c.drawPath(p, paint)
            }
            // halved step by step: a filtered halving averages each 2 x 2 block, where one jump from 4x would skip pixels
            // and break up a thin pen
            var img = big
            var f = SUPERSAMPLE
            while (f > 1) {
                f /= 2
                val next = Bitmap.createScaledBitmap(img, max(16, (bigW / (SUPERSAMPLE / f).toFloat()).roundToInt()), HEIGHT * f, true)
                if (next !== img) img.recycle()
                img = next
            }
            return img
        }

        /**
         * Greedy CTC over the allowed symbols: the best allowed symbol per slice, repeats collapsed, blanks dropped.
         * Pure, so it is tested without the model.
         */
        fun decode(probs: Array<FloatArray>, allowed: BooleanArray, symbols: List<String>): String {
            val sb = StringBuilder()
            var prev = -1
            for (row in probs) {
                var best = 0; var bestP = -1f
                for (k in row.indices) if (allowed[k] && row[k] > bestP) { bestP = row[k]; best = k }
                if (best != prev && best != 0) sb.append(symbols[best])
                prev = best
            }
            return sb.toString().replace(Regex(" {2,}"), " ").trim()
        }

        /** Latin text: ASCII, the Latin-1 letters and signs, the Latin extensions (œ, ß), and typographic quotes and dashes. */
        fun isLatinText(s: String): Boolean = s.isNotEmpty() && s.all { ch ->
            ch in ' '..'~' || ch in '¡'..'ÿ' && ch != '×' && ch != '÷' ||
                ch in 'Ā'..'ſ' || ch in '‘'..'„' || ch == '–' || ch == '…' || ch == '€'
        }
    }
}

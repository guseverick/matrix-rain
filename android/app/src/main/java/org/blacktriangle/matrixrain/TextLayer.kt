// SPDX-License-Identifier: GPL-3.0-or-later
package org.blacktriangle.matrixrain

import kotlin.random.Random

// --- text/layout.py port: normalize + word-wrap a phrase to 1-2 display lines ---

private val WS = Regex("\\s+")
private val REPLACEMENTS = mapOf(
    "—" to "-", "–" to "-", "„" to "«", "“" to "»", "”" to "»",
    "‘" to "\"", "’" to "\"", "×" to "Х", "…" to "…",
)

private fun clean(text: String, charMap: Map<Char, Int>): String {
    var t = WS.replace(text, " ").trim().uppercase()
    for ((src, dst) in REPLACEMENTS) t = t.replace(src, dst)
    val kept = t.filter { it == ' ' || charMap.containsKey(it) }
    return WS.replace(kept, " ").trim()
}

private fun trim(text: String, maxLength: Int): String {
    if (text.length <= maxLength) return text
    var cut = text.lastIndexOf(' ', maxLength - 1)
    if (cut < maxLength / 2) cut = maxLength - 1
    return text.substring(0, cut).trimEnd(' ', '.', ',', '!', '?', ':', '-') + "…"
}

/** Headline -> 1 or 2 display lines, each at most maxLength cells (direct port
 * of layout.prepare_lines — same word-boundary-balancing algorithm). */
fun prepareLines(text: String, charMap: Map<Char, Int>, maxLength: Int): List<String> {
    val cleaned = clean(text, charMap)
    if (cleaned.isEmpty()) return emptyList()
    if (cleaned.length <= maxLength) return listOf(cleaned)

    var best: Pair<Pair<Int, Int>, List<String>>? = null
    for (i in cleaned.indices) {
        if (cleaned[i] != ' ') continue
        val first = cleaned.substring(0, i).trimEnd()
        val second = cleaned.substring(i + 1).trimStart()
        if (first.isEmpty() || second.isEmpty() || first.length > maxLength || second.length > maxLength) continue
        val score = Pair(maxOf(first.length, second.length), if (first.length >= second.length) 0 else 1)
        if (best == null || score < best!!.first) best = Pair(score, listOf(first, second))
    }
    best?.let { return it.second }

    val cut = cleaned.lastIndexOf(' ', maxLength)
    if (cut > 0) {
        val first = cleaned.substring(0, cut).trimEnd()
        val second = trim(cleaned.substring(cut + 1).trimStart(), maxLength)
        return listOf(first, second)
    }
    return listOf(trim(cleaned, maxLength))
}

private operator fun Pair<Int, Int>.compareTo(other: Pair<Int, Int>): Int {
    val c = first.compareTo(other.first)
    return if (c != 0) c else second.compareTo(other.second)
}

// --- text/message.py port: one headline's reveal -> dwell -> erase state machine ---

private enum class MsgState { REVEAL, DWELL, ERASE, DONE }
enum class CellKind { TEXT, SCRAMBLE, FADE }

private const val DWELL_BASE = 6.0f
private const val REVEAL_RATE = 20.0f
private const val ERASE_RATE = 40.0f
private const val SCRAMBLE_WIDTH = 6

class Message(val lines: List<String>, val row: Int, val col: Int, private val rnd: Random) {
    val blockWidth = lines.maxOf { it.length }
    private val lineCols = lines.map { col + (blockWidth - it.length) / 2 }
    private val starts: List<Int>
    val total: Int

    private var state = MsgState.REVEAL
    private var head = 0.0f
    private var dwellLeft: Float
    val isDone get() = state == MsgState.DONE

    init {
        var t = 0
        val s = ArrayList<Int>()
        for (line in lines) { s.add(t); t += line.length }
        starts = s
        total = t
        dwellLeft = DWELL_BASE + 0.055f * total
    }

    /** Advance; returns true if the visible state changed. */
    fun tick(dt: Float): Boolean {
        when (state) {
            MsgState.REVEAL -> {
                head += REVEAL_RATE * dt
                if (head >= total + SCRAMBLE_WIDTH) state = MsgState.DWELL
                return true
            }
            MsgState.DWELL -> {
                dwellLeft -= dt
                if (dwellLeft <= 0) { state = MsgState.ERASE; head = 0f; return true }
                return false
            }
            MsgState.ERASE -> {
                head += ERASE_RATE * dt
                if (head >= total + SCRAMBLE_WIDTH) state = MsgState.DONE
                return true
            }
            MsgState.DONE -> return false
        }
    }

    // (settledLo, settledHi), (headLo, headHi), headKind — in global (concatenated) cells.
    private fun ranges(): Triple<IntRange, IntRange, CellKind> {
        val n = total
        val h = head.toInt()
        return when (state) {
            MsgState.DWELL -> Triple(0 until n, 0 until 0, CellKind.SCRAMBLE)
            MsgState.REVEAL -> {
                val settledHi = (h - SCRAMBLE_WIDTH).coerceIn(0, n)
                Triple(0 until settledHi, settledHi until h.coerceIn(0, n), CellKind.SCRAMBLE)
            }
            MsgState.ERASE -> {
                val gone = (h - SCRAMBLE_WIDTH).coerceIn(0, n)
                Triple(h.coerceIn(0, n) until n, gone until h.coerceIn(0, n), CellKind.FADE)
            }
            MsgState.DONE -> Triple(0 until 0, 0 until 0, CellKind.SCRAMBLE)
        }
    }

    /** (row, col, kind, char-or-glyphIndex) for currently visible cells. */
    fun cells(rainSequenceLength: Int): List<Quad> {
        val (settled, headR, headKind) = ranges()
        val out = ArrayList<Quad>()
        for (k in lines.indices) {
            val line = lines[k]
            val start = starts[k]
            val row = row + k
            val lineCol = lineCols[k]
            for (i in line.indices) {
                val ch = line[i]
                if (ch == ' ') continue
                val g = start + i
                if (g in settled) {
                    out.add(Quad(row, lineCol + i, CellKind.TEXT, ch.code))
                } else if (g in headR) {
                    out.add(Quad(row, lineCol + i, headKind, rnd.nextInt(rainSequenceLength)))
                }
            }
        }
        return out
    }

    /** (row, colStart, colEndExclusive) where rain is suppressed. */
    fun occlusionSpans(): List<Triple<Int, Int, Int>> {
        val h = head.toInt()
        val out = ArrayList<Triple<Int, Int, Int>>()
        for (k in lines.indices) {
            val start = starts[k]
            val length = lines[k].length
            val row = row + k
            val lineCol = lineCols[k]
            when (state) {
                MsgState.DWELL -> out.add(Triple(row, lineCol - 1, lineCol + length + 1))
                MsgState.REVEAL -> {
                    val visible = minOf(length, h - start)
                    if (visible > 0) out.add(Triple(row, lineCol - 1, lineCol + visible + 1))
                }
                MsgState.ERASE -> {
                    val gone = (h - SCRAMBLE_WIDTH - start).coerceIn(0, length)
                    if (gone < length) {
                        val left = if (gone == 0) lineCol - 1 else lineCol + gone
                        out.add(Triple(row, left, lineCol + length + 1))
                    }
                }
                MsgState.DONE -> {}
            }
        }
        return out
    }
}

data class Quad(val row: Int, val col: Int, val kind: CellKind, val value: Int)

// --- text/textstate.py port: spawns Messages, builds the (gridH, gridW, 4) array ---

// Hardcoded, not part of the editable quotes field in Settings — shows up
// occasionally among the regular quotes. Chance is per-spawn, not per-quote,
// so it doesn't dominate a short custom quotes list.
private val CREDIT_PHRASES = listOf("CREATED BY REDKIWI", "GUSEVERICK.COM")
private const val CREDIT_CHANCE = 0.125f // ~1 in 8 spawns

private const val MAX_CONCURRENT = 2
private const val INTERVAL_MIN = 4.0f
private const val INTERVAL_MAX = 10.0f
private const val SCRAMBLE_FPS = 12.0f
private val KIND_LEVEL = mapOf(CellKind.TEXT to 1.0f, CellKind.SCRAMBLE to 0.55f, CellKind.FADE to 0.25f)

class TextLayer(
    private val gridW: Int,
    private val gridH: Int,
    private val charMap: Map<Char, Int>,
    rainSequenceLength: Int,
    private val quotes: List<String>,
    private val horizontal: Boolean,
    private val fallSpeed: Float,
    private val animationSpeed: Float,
) {
    private val rainLen = maxOf(1, rainSequenceLength)
    private val rnd = Random(System.nanoTime())
    private val messages = ArrayList<Message>()
    // Credits (CREDIT_PHRASES) always keep spawning even if the quotes field is empty.
    private var spawnIn = Random.nextDouble(1.0, (INTERVAL_MAX / 2).toDouble()).toFloat()
    private var scrambleIn = 0f
    private var quoteQueue = ArrayList<String>()
    // grid_h x grid_w x 4, row 0 = world BOTTOM row (matches textstate.py).
    private val array = FloatArray(gridH * gridW * 4)

    private fun activationTime(row: Int, col: Int, length: Int): Float {
        val cells = if (horizontal) (col + length) else (row + 1)
        return (cells / (100.0f * fallSpeed) + 8.5f) / animationSpeed + 0.5f
    }

    private fun place(t: Float, blockW: Int, nLines: Int): Pair<Int, Int>? {
        val need = blockW + 4
        if (gridW < need || gridH < nLines + 2) return null
        val occupied = messages.map { Pair(it.row, it.row + it.lines.size - 1) }
        repeat(32) {
            val marginRows = maxOf(1, gridH / 12)
            if (gridH - marginRows - nLines < marginRows) return null
            val row = (marginRows until (gridH - marginRows - nLines + 1)).random(rnd)
            if (occupied.any { (lo, hi) -> row - 2 <= hi && row + nLines + 1 >= lo }) return@repeat
            val col = (2 until (gridW - blockW - 2 + 1)).random(rnd)
            if (t < activationTime(row + nLines - 1, col, blockW)) return@repeat
            return Pair(row, col)
        }
        return null
    }

    private fun nextQuote(): String {
        if (quoteQueue.isEmpty()) {
            quoteQueue = ArrayList(quotes)
            quoteQueue.shuffle(rnd)
        }
        return quoteQueue.removeAt(quoteQueue.size - 1)
    }

    private fun spawn(t: Float) {
        val text = if (rnd.nextFloat() < CREDIT_CHANCE) {
            CREDIT_PHRASES.random(rnd)
        } else if (quotes.isNotEmpty()) {
            nextQuote()
        } else {
            CREDIT_PHRASES.random(rnd) // quotes field emptied — credits keep showing
        }
        // gridW - 6 can go <= 0 on a very narrow surface (e.g. multi-window Android
        // at a large cellSize) — prepareLines()/trim() index text[0 until maxLength-1],
        // which throws on a negative length instead of just skipping this spawn.
        val maxLength = minOf(72, gridW - 6)
        if (maxLength <= 0) return
        val lines = prepareLines(text, charMap, maxLength)
        if (lines.isEmpty()) return
        val blockW = lines.maxOf { it.length }
        val (row, col) = place(t, blockW, lines.size) ?: return
        messages.add(Message(lines, row, col, rnd))
    }

    /** Advance to sim time t; returns the texture array when it changed, else null. */
    fun tick(t: Float, dt: Float): FloatArray? {
        var dirty = false

        spawnIn -= dt
        if (spawnIn <= 0 && messages.size < MAX_CONCURRENT) {
            spawn(t)
            spawnIn = Random.nextDouble(INTERVAL_MIN.toDouble(), INTERVAL_MAX.toDouble()).toFloat()
            dirty = true
        }

        for (m in messages) if (m.tick(dt)) dirty = true
        messages.removeAll { it.isDone }

        if (messages.any { !it.isDone }) {
            scrambleIn -= dt
            if (scrambleIn <= 0) { scrambleIn = 1.0f / SCRAMBLE_FPS; dirty = true }
        }

        if (!dirty) return null

        array.fill(0f)
        for (m in messages) {
            for ((row, a0, b0) in m.occlusionSpans()) {
                if (row !in 0 until gridH) continue
                val a = a0.coerceAtLeast(0)
                val b = b0.coerceAtMost(gridW)
                if (a >= b) continue
                val arrRow = gridH - 1 - row
                for (c in a until b) array[(arrRow * gridW + c) * 4 + 2] = 1.0f
            }
            for ((row, col, kind, value) in m.cells(rainLen)) {
                if (row !in 0 until gridH || col !in 0 until gridW) continue
                val index = if (kind == CellKind.TEXT) (charMap[value.toChar()] ?: continue) else value
                val arrRow = gridH - 1 - row
                val base = (arrRow * gridW + col) * 4
                array[base] = index / 255.0f
                array[base + 1] = KIND_LEVEL.getValue(kind)
            }
        }
        return array
    }
}

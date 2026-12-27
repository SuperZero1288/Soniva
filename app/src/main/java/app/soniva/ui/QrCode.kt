package app.soniva.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.abs

/**
 * Pure-Kotlin ISO/IEC 18004 Byte-mode ECC-L QR Code encoder (Versions 1..6, up to 134 UTF-8 bytes).
 * Zero external dependencies, works offline down to Android 4.0 (API 14).
 */
object QrCode {
    // Version 1..6 ECC Level L: (totalDataCodewords, eccCodewordsPerBlock, numBlocks)
    private data class VerSpec(val version: Int, val dataCw: Int, val eccPerBlock: Int, val blocks: Int)

    private val SPECS = arrayOf(
        VerSpec(1, 19, 7, 1),
        VerSpec(2, 34, 10, 1),
        VerSpec(3, 55, 15, 1),
        VerSpec(4, 80, 20, 1),
        VerSpec(5, 108, 26, 1),
        VerSpec(6, 136, 18, 2),
    )

    fun encode(text: String): Array<BooleanArray> {
        val utf8 = text.toByteArray(Charsets.UTF_8)
        val spec = SPECS.firstOrNull { utf8.size <= it.dataCw - 2 }
            ?: throw IllegalArgumentException("QR payload too long (${utf8.size} bytes)")
        val dataBytes = buildDataCodewords(utf8, spec.dataCw)
        val finalCw = interleaveWithEcc(dataBytes, spec)

        val size = 17 + 4 * spec.version
        val baseMod = Array(size) { BooleanArray(size) }
        val isFunc = Array(size) { BooleanArray(size) }
        drawFunctionPatterns(spec.version, size, baseMod, isFunc)
        placeCodewords(size, baseMod, isFunc, finalCw)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestGrid = baseMod
        for (mask in 0..7) {
            val cand = Array(size) { y -> baseMod[y].clone() }
            applyMask(size, cand, isFunc, mask)
            drawFormatBits(size, cand, isFunc = null, mask = mask)
            val pen = penaltyScore(size, cand)
            if (pen < bestPenalty) {
                bestPenalty = pen
                bestMask = mask
                bestGrid = cand
            }
        }
        drawFormatBits(size, bestGrid, isFunc = null, mask = bestMask)
        return bestGrid
    }

    private fun buildDataCodewords(utf8: ByteArray, totalDataCw: Int): IntArray {
        val capBits = totalDataCw * 8
        val bits = ArrayList<Int>(capBits)
        fun pushBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add((value ushr i) and 1)
        }
        pushBits(0b0100, 4) // Byte mode
        pushBits(utf8.size, 8) // 8-bit char count for Versions 1..9
        for (b in utf8) pushBits(b.toInt() and 0xFF, 8)
        val term = minOf(4, capBits - bits.size)
        repeat(term) { bits.add(0) }
        while (bits.size % 8 != 0) bits.add(0)
        val out = IntArray(totalDataCw)
        val filled = bits.size / 8
        for (i in 0 until filled) {
            var v = 0
            for (j in 0..7) v = (v shl 1) or bits[i * 8 + j]
            out[i] = v
        }
        for (i in filled until totalDataCw) {
            out[i] = if ((i - filled) % 2 == 0) 0xEC else 0x11
        }
        return out
    }

    private fun interleaveWithEcc(data: IntArray, spec: VerSpec): IntArray {
        val dataPerBlock = spec.dataCw / spec.blocks
        val gen = rsGenerator(spec.eccPerBlock)
        val dataBlocks = Array(spec.blocks) { b ->
            data.copyOfRange(b * dataPerBlock, (b + 1) * dataPerBlock)
        }
        val eccBlocks = Array(spec.blocks) { b -> rsRemainder(dataBlocks[b], gen) }
        val out = IntArray(spec.dataCw + spec.eccPerBlock * spec.blocks)
        var k = 0
        for (col in 0 until dataPerBlock) {
            for (b in 0 until spec.blocks) out[k++] = dataBlocks[b][col]
        }
        for (col in 0 until spec.eccPerBlock) {
            for (b in 0 until spec.blocks) out[k++] = eccBlocks[b][col]
        }
        return out
    }

    private fun gfMul(a: Int, b: Int): Int {
        var x = a; var y = b; var r = 0
        for (i in 0..7) {
            if ((y and 1) != 0) r = r xor x
            val hi = x and 0x80
            x = (x shl 1) and 0xFF
            if (hi != 0) x = x xor 0x1D
            y = y ushr 1
        }
        return r
    }

    private fun rsGenerator(degree: Int): IntArray {
        var g = intArrayOf(1)
        var root = 1
        for (i in 0 until degree) {
            val next = IntArray(g.size + 1)
            for (j in g.indices) {
                next[j] = next[j] xor g[j]
                next[j + 1] = next[j + 1] xor gfMul(g[j], root)
            }
            g = next
            root = gfMul(root, 0x02)
        }
        return g.copyOfRange(1, g.size)
    }

    private fun rsRemainder(data: IntArray, gen: IntArray): IntArray {
        val rem = IntArray(gen.size)
        for (b in data) {
            val factor = (b and 0xFF) xor rem[0]
            if (rem.size > 1) System.arraycopy(rem, 1, rem, 0, rem.size - 1)
            rem[rem.size - 1] = 0
            for (j in gen.indices) rem[j] = rem[j] xor gfMul(gen[j], factor)
        }
        return rem
    }

    private fun drawFunctionPatterns(version: Int, size: Int, mod: Array<BooleanArray>, isFunc: Array<BooleanArray>) {
        fun setFunc(x: Int, y: Int, dark: Boolean) {
            mod[y][x] = dark
            isFunc[y][x] = true
        }
        fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val x = cx + dx; val y = cy + dy
                    if (x in 0 until size && y in 0 until size) {
                        val dist = maxOf(abs(dx), abs(dy))
                        setFunc(x, y, dist != 2 && dist != 4)
                    }
                }
            }
        }
        drawFinder(3, 3)
        drawFinder(size - 4, 3)
        drawFinder(3, size - 4)

        for (i in 0 until size) {
            if (!isFunc[6][i]) setFunc(i, 6, i % 2 == 0)
            if (!isFunc[i][6]) setFunc(6, i, i % 2 == 0)
        }

        if (version >= 2) {
            val ax = size - 7; val ay = size - 7
            for (dy in -2..2) {
                for (dx in -2..2) {
                    setFunc(ax + dx, ay + dy, maxOf(abs(dx), abs(dy)) != 1)
                }
            }
        }
        // Reserve format info + dark module slots
        drawFormatBits(size, mod, isFunc, mask = 0)
    }

    internal fun formatBitsForLevelL(mask: Int): Int {
        val data5 = (0b01 shl 3) or (mask and 7) // Level L = 01
        var rem = data5 shl 10
        for (b in 14 downTo 10) {
            if (((rem ushr b) and 1) != 0) rem = rem xor (0x537 shl (b - 10))
        }
        return ((data5 shl 10) or rem) xor 0x5412
    }

    private fun drawFormatBits(size: Int, mod: Array<BooleanArray>, isFunc: Array<BooleanArray>?, mask: Int) {
        val bits = formatBitsForLevelL(mask)
        fun bit(i: Int) = ((bits ushr i) and 1) != 0
        fun put(x: Int, y: Int, v: Boolean) {
            mod[y][x] = v
            isFunc?.get(y)?.set(x, true)
        }
        for (i in 0..5) put(8, i, bit(i))
        put(8, 7, bit(6))
        put(8, 8, bit(7))
        put(7, 8, bit(8))
        for (i in 9..14) put(14 - i, 8, bit(i))

        for (i in 0..7) put(size - 1 - i, 8, bit(i))
        for (i in 8..14) put(8, size - 15 + i, bit(i))
        put(8, size - 8, true) // Dark module
    }

    private fun placeCodewords(size: Int, mod: Array<BooleanArray>, isFunc: Array<BooleanArray>, cw: IntArray) {
        var bitIdx = 0
        val totalBits = cw.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            val upward = ((right + 1) and 2) == 0
            for (vert in 0 until size) {
                val y = if (upward) size - 1 - vert else vert
                for (j in 0..1) {
                    val x = right - j
                    if (!isFunc[y][x]) {
                        val dark = if (bitIdx < totalBits) {
                            ((cw[bitIdx ushr 3] ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else false
                        mod[y][x] = dark
                        bitIdx++
                    }
                }
            }
            right -= 2
        }
    }

    internal fun maskBit(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> (y / 2 + x / 3) % 2 == 0
        5 -> (x * y) % 2 + (x * y) % 3 == 0
        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
        else -> (((x + y) % 2) + ((x * y) % 3)) % 2 == 0
    }

    private fun applyMask(size: Int, mod: Array<BooleanArray>, isFunc: Array<BooleanArray>, mask: Int) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (!isFunc[y][x] && maskBit(mask, x, y)) mod[y][x] = !mod[y][x]
            }
        }
    }

    private fun penaltyScore(size: Int, mod: Array<BooleanArray>): Int {
        var score = 0
        for (y in 0 until size) {
            var runLen = 1
            for (x in 1 until size) {
                if (mod[y][x] == mod[y][x - 1]) {
                    runLen++
                    if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                } else runLen = 1
            }
        }
        for (x in 0 until size) {
            var runLen = 1
            for (y in 1 until size) {
                if (mod[y][x] == mod[y - 1][x]) {
                    runLen++
                    if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                } else runLen = 1
            }
        }
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = mod[y][x]
                if (c == mod[y][x + 1] && c == mod[y + 1][x] && c == mod[y + 1][x + 1]) score += 3
            }
        }
        var dark = 0
        for (y in 0 until size) for (x in 0 until size) if (mod[y][x]) dark++
        val total = size * size
        val k = (abs(dark * 20 - total * 10) + total - 1) / total - 1
        if (k > 0) score += k * 10
        return score
    }
}

/** High-contrast rounded QR code view (white quiet-zone card + crisp dark modules) for instant camera scanning. */
@SuppressLint("ViewConstructor")
class QrCodeView(ctx: Context, private val sizeDp: Int = 164) : View(ctx) {
    private var matrix: Array<BooleanArray>? = null
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF111116.toInt() }
    private val rect = RectF()

    fun setContent(text: String) {
        matrix = try { QrCode.encode(text) } catch (_: Throwable) { null }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val px = dp(sizeDp)
        setMeasuredDimension(px, px)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        rect.set(0f, 0f, w, h)
        val rad = dpf(18f)
        canvas.drawRoundRect(rect, rad, rad, cardPaint)
        val grid = matrix ?: return
        val n = grid.size
        val quiet = 3f
        val cell = minOf(w, h) / (n + quiet * 2f)
        val ox = (w - n * cell) * 0.5f
        val oy = (h - n * cell) * 0.5f
        val modR = (cell * 0.22f).coerceAtLeast(0.5f)
        for (y in 0 until n) {
            val row = grid[y]
            val top = oy + y * cell
            for (x in 0 until n) {
                if (row[x]) {
                    val left = ox + x * cell
                    rect.set(left, top, left + cell + 0.35f, top + cell + 0.35f)
                    canvas.drawRoundRect(rect, modR, modR, dotPaint)
                }
            }
        }
    }
}

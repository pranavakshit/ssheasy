package `in`.pranavakshit.easyssh.terminal

import kotlin.math.max
import kotlin.math.min

/**
 * Cell color encoding:
 * -1 = default foreground/background
 * 0..15 = standard/bright ANSI palette index
 * 16..255 = xterm 256-color palette index
 * >= 0x1000000 = 24-bit RGB packed as (0x1000000 or (r shl 16) or (g shl 8) or b)
 */
data class TermCell(
    var ch: Char = ' ',
    var fg: Int = -1,
    var bg: Int = -1,
    var bold: Boolean = false,
    var dim: Boolean = false,
    var italic: Boolean = false,
    var underline: Boolean = false,
    var inverse: Boolean = false,
) {
    fun resetTo(fgColor: Int = -1, bgColor: Int = -1) {
        ch = ' '
        fg = fgColor
        bg = bgColor
        bold = false
        dim = false
        italic = false
        underline = false
        inverse = false
    }

    fun copyFrom(other: TermCell) {
        ch = other.ch
        fg = other.fg
        bg = other.bg
        bold = other.bold
        dim = other.dim
        italic = other.italic
        underline = other.underline
        inverse = other.inverse
    }
}

/**
 * Thread-safe terminal screen & scrollback ring buffer supporting alternate screen
 * (vim, htop, nano, less), scroll regions (DECSTBM), 256/RGB colors, and text copy.
 */
class TerminalBuffer(
    initialCols: Int = 80,
    initialRows: Int = 24,
    private val maxScrollback: Int = 5000,
) {
    val lock = Any()

    var cols: Int = initialCols.coerceIn(20, 400)
        private set
    var rows: Int = initialRows.coerceIn(6, 200)
        private set

    var cursorX: Int = 0
    var cursorY: Int = 0
    var cursorVisible: Boolean = true
    private var savedX = 0
    private var savedY = 0
    private var wrapPending = false

    // Active SGR pen state
    var penFg = -1
    var penBg = -1
    var penBold = false
    var penDim = false
    var penItalic = false
    var penUnderline = false
    var penInverse = false

    var scrollTop = 0
    var scrollBottom = rows - 1
    var inAltScreen = false
        private set

    private var mainGrid: Array<Array<TermCell>> = allocGrid(rows, cols)
    private var altGrid: Array<Array<TermCell>> = allocGrid(rows, cols)
    private val scrollback = ArrayDeque<Array<TermCell>>()

    private var mainSavedCursor = 0 to 0

    private fun allocGrid(r: Int, c: Int): Array<Array<TermCell>> =
        Array(r) { Array(c) { TermCell() } }

    fun activeGrid(): Array<Array<TermCell>> = if (inAltScreen) altGrid else mainGrid

    fun resize(newCols: Int, newRows: Int) = synchronized(lock) {
        val nc = newCols.coerceIn(20, 400)
        val nr = newRows.coerceIn(6, 200)
        if (nc == cols && nr == rows) return
        mainGrid = resizeGrid(mainGrid, nc, nr)
        altGrid = resizeGrid(altGrid, nc, nr)
        cols = nc
        rows = nr
        scrollTop = 0
        scrollBottom = rows - 1
        cursorX = cursorX.coerceIn(0, cols - 1)
        cursorY = cursorY.coerceIn(0, rows - 1)
        wrapPending = false
    }

    private fun resizeGrid(old: Array<Array<TermCell>>, nc: Int, nr: Int): Array<Array<TermCell>> {
        val next = allocGrid(nr, nc)
        val copyR = min(old.size, nr)
        for (y in 0 until copyR) {
            val copyC = min(old[y].size, nc)
            for (x in 0 until copyC) {
                next[y][x].copyFrom(old[y][x])
            }
        }
        return next
    }

    fun resetPen() {
        penFg = -1
        penBg = -1
        penBold = false
        penDim = false
        penItalic = false
        penUnderline = false
        penInverse = false
    }

    fun saveCursor() {
        savedX = cursorX
        savedY = cursorY
    }

    fun restoreCursor() {
        cursorX = savedX.coerceIn(0, cols - 1)
        cursorY = savedY.coerceIn(0, rows - 1)
        wrapPending = false
    }

    fun enterAltScreen() {
        if (inAltScreen) return
        mainSavedCursor = cursorX to cursorY
        inAltScreen = true
        altGrid = allocGrid(rows, cols)
        cursorX = 0
        cursorY = 0
        scrollTop = 0
        scrollBottom = rows - 1
        wrapPending = false
    }

    fun exitAltScreen() {
        if (!inAltScreen) return
        inAltScreen = false
        cursorX = mainSavedCursor.first.coerceIn(0, cols - 1)
        cursorY = mainSavedCursor.second.coerceIn(0, rows - 1)
        scrollTop = 0
        scrollBottom = rows - 1
        wrapPending = false
    }

    fun putChar(ch: Char) {
        if (ch == '\u0000') return
        if (wrapPending) {
            cursorX = 0
            lineFeed()
            wrapPending = false
        }
        val g = activeGrid()
        val cell = g[cursorY][cursorX]
        cell.ch = ch
        cell.fg = penFg
        cell.bg = penBg
        cell.bold = penBold
        cell.dim = penDim
        cell.italic = penItalic
        cell.underline = penUnderline
        cell.inverse = penInverse

        if (cursorX == cols - 1) {
            wrapPending = true
        } else {
            cursorX++
        }
    }

    fun carriageReturn() {
        cursorX = 0
        wrapPending = false
    }

    fun backspace() {
        if (cursorX > 0) cursorX--
        wrapPending = false
    }

    fun tab() {
        val next = ((cursorX / 8) + 1) * 8
        cursorX = min(next, cols - 1)
        wrapPending = false
    }

    fun lineFeed() {
        wrapPending = false
        if (cursorY == scrollBottom) {
            scrollUp(1)
        } else if (cursorY < rows - 1) {
            cursorY++
        }
    }

    fun reverseIndex() {
        wrapPending = false
        if (cursorY == scrollTop) {
            scrollDown(1)
        } else if (cursorY > 0) {
            cursorY--
        }
    }

    fun scrollUp(n: Int) {
        val g = activeGrid()
        val top = scrollTop.coerceIn(0, rows - 1)
        val bot = scrollBottom.coerceIn(top, rows - 1)
        repeat(n.coerceAtLeast(1)) {
            if (!inAltScreen && top == 0) {
                val copy = Array(cols) { x -> TermCell().also { it.copyFrom(g[0][x]) } }
                scrollback.addLast(copy)
                while (scrollback.size > maxScrollback) scrollback.removeFirst()
            }
            for (y in top until bot) {
                for (x in 0 until cols) {
                    g[y][x].copyFrom(g[y + 1][x])
                }
            }
            for (x in 0 until cols) g[bot][x].resetTo(-1, penBg)
        }
    }

    fun scrollDown(n: Int) {
        val g = activeGrid()
        val top = scrollTop.coerceIn(0, rows - 1)
        val bot = scrollBottom.coerceIn(top, rows - 1)
        repeat(n.coerceAtLeast(1)) {
            for (y in bot downTo top + 1) {
                for (x in 0 until cols) {
                    g[y][x].copyFrom(g[y - 1][x])
                }
            }
            for (x in 0 until cols) g[top][x].resetTo(-1, penBg)
        }
    }

    fun eraseDisplay(mode: Int) {
        val g = activeGrid()
        when (mode) {
            0 -> {
                eraseLine(0)
                for (y in cursorY + 1 until rows) {
                    for (x in 0 until cols) g[y][x].resetTo(-1, penBg)
                }
            }
            1 -> {
                for (y in 0 until cursorY) {
                    for (x in 0 until cols) g[y][x].resetTo(-1, penBg)
                }
                eraseLine(1)
            }
            2, 3 -> {
                for (y in 0 until rows) {
                    for (x in 0 until cols) g[y][x].resetTo(-1, penBg)
                }
                if (mode == 3) scrollback.clear()
            }
        }
    }

    fun eraseLine(mode: Int) {
        val row = activeGrid()[cursorY]
        when (mode) {
            0 -> for (x in cursorX until cols) row[x].resetTo(-1, penBg)
            1 -> for (x in 0..cursorX.coerceAtMost(cols - 1)) row[x].resetTo(-1, penBg)
            2 -> for (x in 0 until cols) row[x].resetTo(-1, penBg)
        }
    }

    fun insertLines(n: Int) {
        val g = activeGrid()
        if (cursorY < scrollTop || cursorY > scrollBottom) return
        val count = min(n.coerceAtLeast(1), scrollBottom - cursorY + 1)
        for (y in scrollBottom downTo cursorY + count) {
            for (x in 0 until cols) g[y][x].copyFrom(g[y - count][x])
        }
        for (y in cursorY until cursorY + count) {
            for (x in 0 until cols) g[y][x].resetTo(-1, penBg)
        }
    }

    fun deleteLines(n: Int) {
        val g = activeGrid()
        if (cursorY < scrollTop || cursorY > scrollBottom) return
        val count = min(n.coerceAtLeast(1), scrollBottom - cursorY + 1)
        for (y in cursorY..scrollBottom - count) {
            for (x in 0 until cols) g[y][x].copyFrom(g[y + count][x])
        }
        for (y in (scrollBottom - count + 1)..scrollBottom) {
            for (x in 0 until cols) g[y][x].resetTo(-1, penBg)
        }
    }

    fun deleteChars(n: Int) {
        val row = activeGrid()[cursorY]
        val count = min(n.coerceAtLeast(1), cols - cursorX)
        for (x in cursorX until cols - count) row[x].copyFrom(row[x + count])
        for (x in (cols - count) until cols) row[x].resetTo(-1, penBg)
    }

    fun insertChars(n: Int) {
        val row = activeGrid()[cursorY]
        val count = min(n.coerceAtLeast(1), cols - cursorX)
        for (x in cols - 1 downTo cursorX + count) row[x].copyFrom(row[x - count])
        for (x in cursorX until min(cursorX + count, cols)) row[x].resetTo(-1, penBg)
    }

    fun moveTo(col: Int, row: Int) {
        cursorX = col.coerceIn(0, cols - 1)
        cursorY = row.coerceIn(0, rows - 1)
        wrapPending = false
    }

    fun moveRel(dx: Int, dy: Int) {
        cursorX = (cursorX + dx).coerceIn(0, cols - 1)
        cursorY = (cursorY + dy).coerceIn(0, rows - 1)
        wrapPending = false
    }

    fun snapshotVisibleText(): String = synchronized(lock) {
        val g = activeGrid()
        buildString {
            for (y in 0 until rows) {
                val line = String(CharArray(cols) { x -> g[y][x].ch }).trimEnd()
                append(line)
                if (y < rows - 1) append('\n')
            }
        }.trimEnd()
    }

    fun scrollbackSize(): Int = synchronized(lock) {
        if (inAltScreen) 0 else scrollback.size
    }

    fun rowAt(virtualIndex: Int): Array<TermCell> {
        val sbSize = if (inAltScreen) 0 else scrollback.size
        return if (virtualIndex < sbSize) {
            scrollback[virtualIndex]
        } else {
            activeGrid()[(virtualIndex - sbSize).coerceIn(0, rows - 1)]
        }
    }

    fun clearAll() = synchronized(lock) {
        inAltScreen = false
        mainGrid = allocGrid(rows, cols)
        altGrid = allocGrid(rows, cols)
        scrollback.clear()
        cursorX = 0
        cursorY = 0
        cursorVisible = true
        scrollTop = 0
        scrollBottom = rows - 1
        resetPen()
    }

    companion object {
        fun packRgb(r: Int, g: Int, b: Int): Int =
            0x1000000 or ((r.coerceIn(0, 255)) shl 16) or ((g.coerceIn(0, 255)) shl 8) or b.coerceIn(0, 255)
    }
}

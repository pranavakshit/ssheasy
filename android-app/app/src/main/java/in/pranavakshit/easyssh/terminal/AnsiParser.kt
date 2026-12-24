package `in`.pranavakshit.easyssh.terminal

/**
 * Streaming VT100 / xterm-256color ANSI state machine feeding a [TerminalBuffer].
 * Handles CSI cursor/erase/scroll/region, SGR 16/256/24-bit RGB, alt-screen, and OSC skipping.
 */
class AnsiParser(private val buffer: TerminalBuffer) {
    private enum class State { GROUND, ESC, CSI, OSC, OSC_ESC, CHARSET }

    private var state = State.GROUND
    private val csiBuf = StringBuilder()

    fun feed(text: String) = synchronized(buffer.lock) {
        for (ch in text) {
            when (state) {
                State.GROUND -> handleGround(ch)
                State.ESC -> handleEsc(ch)
                State.CSI -> handleCsi(ch)
                State.OSC -> if (ch == '\u0007') state = State.GROUND else if (ch == '\u001B') state = State.OSC_ESC
                State.OSC_ESC -> state = if (ch == '\\') State.GROUND else State.OSC
                State.CHARSET -> state = State.GROUND
            }
        }
    }

    private fun handleGround(ch: Char) {
        when (ch) {
            '\u001B' -> state = State.ESC
            '\r' -> buffer.carriageReturn()
            '\n', '\u000B', '\u000C' -> buffer.lineFeed()
            '\b' -> buffer.backspace()
            '\t' -> buffer.tab()
            '\u0007' -> { /* bell ignored */ }
            else -> if (ch.code >= 0x20) buffer.putChar(ch)
        }
    }

    private fun handleEsc(ch: Char) {
        state = State.GROUND
        when (ch) {
            '[' -> {
                csiBuf.setLength(0)
                state = State.CSI
            }
            ']' -> state = State.OSC
            '(', ')', '*', '+' -> state = State.CHARSET
            '7' -> buffer.saveCursor()
            '8' -> buffer.restoreCursor()
            'M' -> buffer.reverseIndex()
            'D' -> buffer.lineFeed()
            'E' -> {
                buffer.carriageReturn()
                buffer.lineFeed()
            }
            'c' -> buffer.clearAll()
        }
    }

    private fun handleCsi(ch: Char) {
        if (ch.code in 0x40..0x7E) {
            dispatchCsi(csiBuf.toString(), ch)
            state = State.GROUND
        } else if (csiBuf.length < 128) {
            csiBuf.append(ch)
        }
    }

    private fun dispatchCsi(raw: String, finalCh: Char) {
        val isPrivate = raw.startsWith('?')
        val cleaned = if (isPrivate || raw.startsWith('>') || raw.startsWith('!')) raw.substring(1) else raw
        val params = if (cleaned.isEmpty()) {
            emptyList()
        } else {
            cleaned.split(';').map { it.toIntOrNull() ?: 0 }
        }
        fun p(idx: Int, def: Int = 1): Int {
            val v = params.getOrNull(idx) ?: 0
            return if (v == 0) def else v
        }

        if (isPrivate) {
            when (finalCh) {
                'h' -> params.forEach {
                    when (it) {
                        1049, 47, 1047 -> buffer.enterAltScreen()
                        25 -> buffer.cursorVisible = true
                    }
                }
                'l' -> params.forEach {
                    when (it) {
                        1049, 47, 1047 -> buffer.exitAltScreen()
                        25 -> buffer.cursorVisible = false
                    }
                }
            }
            return
        }

        when (finalCh) {
            'A' -> buffer.moveRel(0, -p(0))
            'B' -> buffer.moveRel(0, p(0))
            'C' -> buffer.moveRel(p(0), 0)
            'D' -> buffer.moveRel(-p(0), 0)
            'E' -> {
                buffer.moveRel(0, p(0))
                buffer.carriageReturn()
            }
            'F' -> {
                buffer.moveRel(0, -p(0))
                buffer.carriageReturn()
            }
            'G' -> buffer.moveTo(p(0) - 1, buffer.cursorY)
            'd' -> buffer.moveTo(buffer.cursorX, p(0) - 1)
            'H', 'f' -> buffer.moveTo(p(1) - 1, p(0) - 1)
            'J' -> buffer.eraseDisplay(params.getOrNull(0) ?: 0)
            'K' -> buffer.eraseLine(params.getOrNull(0) ?: 0)
            'L' -> buffer.insertLines(p(0))
            'M' -> buffer.deleteLines(p(0))
            'P' -> buffer.deleteChars(p(0))
            '@' -> buffer.insertChars(p(0))
            'S' -> buffer.scrollUp(p(0))
            'T' -> buffer.scrollDown(p(0))
            'r' -> {
                val top = (p(0, 1) - 1).coerceIn(0, buffer.rows - 1)
                val bot = (p(1, buffer.rows) - 1).coerceIn(top, buffer.rows - 1)
                buffer.scrollTop = top
                buffer.scrollBottom = bot
                buffer.moveTo(0, 0)
            }
            's' -> buffer.saveCursor()
            'u' -> buffer.restoreCursor()
            'm' -> applySgr(if (params.isEmpty()) listOf(0) else params)
            'X' -> {
                val row = buffer.activeGrid()[buffer.cursorY]
                val end = (buffer.cursorX + p(0)).coerceAtMost(buffer.cols)
                for (x in buffer.cursorX until end) row[x].resetTo(-1, buffer.penBg)
            }
        }
    }

    private fun applySgr(params: List<Int>) {
        var i = 0
        while (i < params.size) {
            when (val code = params[i]) {
                0 -> buffer.resetPen()
                1 -> buffer.penBold = true
                2 -> buffer.penDim = true
                3 -> buffer.penItalic = true
                4 -> buffer.penUnderline = true
                7 -> buffer.penInverse = true
                22 -> {
                    buffer.penBold = false
                    buffer.penDim = false
                }
                23 -> buffer.penItalic = false
                24 -> buffer.penUnderline = false
                27 -> buffer.penInverse = false
                in 30..37 -> buffer.penFg = code - 30
                39 -> buffer.penFg = -1
                in 40..47 -> buffer.penBg = code - 40
                49 -> buffer.penBg = -1
                in 90..97 -> buffer.penFg = (code - 90) + 8
                in 100..107 -> buffer.penBg = (code - 100) + 8
                38, 48 -> {
                    val isFg = code == 38
                    val mode = params.getOrNull(i + 1)
                    if (mode == 5) {
                        val colorIdx = (params.getOrNull(i + 2) ?: 0).coerceIn(0, 255)
                        if (isFg) buffer.penFg = colorIdx else buffer.penBg = colorIdx
                        i += 2
                    } else if (mode == 2) {
                        val r = params.getOrNull(i + 2) ?: 0
                        val g = params.getOrNull(i + 3) ?: 0
                        val b = params.getOrNull(i + 4) ?: 0
                        val packed = TerminalBuffer.packRgb(r, g, b)
                        if (isFg) buffer.penFg = packed else buffer.penBg = packed
                        i += 4
                    }
                }
            }
            i++
        }
    }
}

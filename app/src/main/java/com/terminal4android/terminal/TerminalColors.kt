package com.terminal4android.terminal

data class TerminalTheme(
    val name: String,
    val background: Int,
    val chromeBackground: Int,
    val chromeBorder: Int,
    val foreground: Int,
    val accent: Int,
    val cursor: Int,
    val selection: Int,
    val palette16: IntArray
)

object TerminalThemes {
    val CarbonBlack = TerminalTheme(
        name = "Carbon Black",
        background = 0xFF0A0A0C.toInt(),
        chromeBackground = 0xFF111114.toInt(),
        chromeBorder = 0xFF242429.toInt(),
        foreground = 0xFFE4E4E7.toInt(),
        accent = 0xFF4ADE80.toInt(),
        cursor = 0xFF4ADE80.toInt(),
        selection = 0x553F3F46,
        palette16 = intArrayOf(
            0xFF18181B.toInt(), // 0 Black
            0xFFF87171.toInt(), // 1 Red
            0xFF4ADE80.toInt(), // 2 Green
            0xFFFACC15.toInt(), // 3 Yellow
            0xFF60A5FA.toInt(), // 4 Blue
            0xFFC084FC.toInt(), // 5 Magenta
            0xFF2DD4BF.toInt(), // 6 Teal/Cyan
            0xFFD4D4D8.toInt(), // 7 White
            0xFF52525B.toInt(), // 8 Bright Black
            0xFFFCA5A5.toInt(), // 9 Bright Red
            0xFF86EFAC.toInt(), // 10 Bright Green
            0xFFFDE047.toInt(), // 11 Bright Yellow
            0xFF93C5FD.toInt(), // 12 Bright Blue
            0xFFD8B4FE.toInt(), // 13 Bright Magenta
            0xFF5EEAD4.toInt(), // 14 Bright Cyan
            0xFFFAFAFA.toInt()  // 15 Bright White
        )
    )

    val OledBlack = TerminalTheme(
        name = "OLED Pure Black",
        background = 0xFF000000.toInt(),
        chromeBackground = 0xFF09090B.toInt(),
        chromeBorder = 0xFF1F1F23.toInt(),
        foreground = 0xFFF4F4F5.toInt(),
        accent = 0xFF22C55E.toInt(),
        cursor = 0xFF22C55E.toInt(),
        selection = 0x553F3F46,
        palette16 = intArrayOf(
            0xFF121214.toInt(),
            0xFFEF4444.toInt(),
            0xFF22C55E.toInt(),
            0xFFEAB308.toInt(),
            0xFF3B82F6.toInt(),
            0xFFA855F7.toInt(),
            0xFF14B8A6.toInt(),
            0xFFE4E4E7.toInt(),
            0xFF52525B.toInt(),
            0xFFF87171.toInt(),
            0xFF4ADE80.toInt(),
            0xFFFACC15.toInt(),
            0xFF60A5FA.toInt(),
            0xFFC084FC.toInt(),
            0xFF2DD4BF.toInt(),
            0xFFFFFFFF.toInt()
        )
    )

    val MacPro = TerminalTheme(
        name = "macOS Pro",
        background = 0xFF121214.toInt(),
        chromeBackground = 0xFF18181B.toInt(),
        chromeBorder = 0xFF2B2B30.toInt(),
        foreground = 0xFFF2F4F8.toInt(),
        accent = 0xFF4AF626.toInt(),
        cursor = 0xFF4AF626.toInt(),
        selection = 0x5552525B,
        palette16 = intArrayOf(
            0xFF000000.toInt(),
            0xFFFF5555.toInt(),
            0xFF50FA7B.toInt(),
            0xFFF1FA8C.toInt(),
            0xFF6272A4.toInt(),
            0xFFFF79C6.toInt(),
            0xFF8BE9FD.toInt(),
            0xFFBFBFBF.toInt(),
            0xFF4D4D4D.toInt(),
            0xFFFF6E6E.toInt(),
            0xFF69FF94.toInt(),
            0xFFFFFFA5.toInt(),
            0xFFD6ACFF.toInt(),
            0xFFFF92DF.toInt(),
            0xFFA4FFFF.toInt(),
            0xFFFFFFFF.toInt()
        )
    )

    val MonokaiDark = TerminalTheme(
        name = "Monokai Charcoal",
        background = 0xFF171715.toInt(),
        chromeBackground = 0xFF1E1E1B.toInt(),
        chromeBorder = 0xFF2F2F2A.toInt(),
        foreground = 0xFFF8F8F2.toInt(),
        accent = 0xFFA6E22E.toInt(),
        cursor = 0xFFA6E22E.toInt(),
        selection = 0x5549483E,
        palette16 = intArrayOf(
            0xFF272822.toInt(),
            0xFFF92672.toInt(),
            0xFFA6E22E.toInt(),
            0xFFF4BF75.toInt(),
            0xFF66D9EF.toInt(),
            0xFFAE81FF.toInt(),
            0xFFA1EFE4.toInt(),
            0xFFF8F8F2.toInt(),
            0xFF75715E.toInt(),
            0xFFF92672.toInt(),
            0xFFA6E22E.toInt(),
            0xFFF4BF75.toInt(),
            0xFF66D9EF.toInt(),
            0xFFAE81FF.toInt(),
            0xFFA1EFE4.toInt(),
            0xFFF9F8F5.toInt()
        )
    )

    val All = listOf(CarbonBlack, OledBlack, MacPro, MonokaiDark)

    private val xterm256Base: IntArray by lazy {
        IntArray(256).also { table ->
            val steps = intArrayOf(0, 95, 135, 175, 215, 255)
            for (r in 0..5) {
                for (g in 0..5) {
                    for (b in 0..5) {
                        val idx = 16 + r * 36 + g * 6 + b
                        table[idx] = (0xFF shl 24) or (steps[r] shl 16) or (steps[g] shl 8) or steps[b]
                    }
                }
            }
            for (i in 0..23) {
                val v = 8 + i * 10
                table[232 + i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
    }

    fun resolveColor(colorCode: Int, isForeground: Boolean, theme: TerminalTheme): Int {
        if (colorCode == COLOR_DEFAULT) {
            return if (isForeground) theme.foreground else theme.background
        }
        if ((colorCode and COLOR_RGB_FLAG) != 0) {
            return (0xFF shl 24) or (colorCode and 0x00FFFFFF)
        }
        val index = colorCode and 0xFF
        return if (index < 16) theme.palette16[index] else xterm256Base[index]
    }

    const val COLOR_DEFAULT = -1
    const val COLOR_RGB_FLAG = 0x01000000
}

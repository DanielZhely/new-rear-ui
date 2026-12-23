package com.newrearui.launcher.rear

/**
 * Tiered color palettes shared by BOTH the fullscreen charging animation and the Battery widget's
 * sloshing background liquid.
 *
 * Battery thresholds:
 * - <= 20%   : Red
 * - 21..40%  : Orange
 * - 41..70%  : Yellow
 * - 71..95%  : Blue
 * - > 95%    : Green
 */
data class BatteryLiquidPalette(
    val tierName: String,
    val veilTop: Int,
    val veilMid: Int,
    val veilBottom: Int,
    val glowColor: Int,
    val backWaveStops: IntArray,
    val frontWaveStops: IntArray,
    val crestGlow: Int,
    val crestCore: Int,
    val bubbleRgb: Int,
    val boltGlow: Int,
    val boltFill: Int,
    val pillBg: Int,
    val pillStroke: Int,
    val pillText: Int,
) {
    companion object {
        private val RED = BatteryLiquidPalette(
            tierName = "red",
            veilTop = 0x66090203,
            veilMid = 0x85160507.toInt(),
            veilBottom = 0x9E27080B.toInt(),
            glowColor = 0x00EF4444,
            backWaveStops = intArrayOf(0x88F87171.toInt(), 0xB8DC2626.toInt(), 0xCC7F1D1D.toInt()),
            frontWaveStops = intArrayOf(0xDCFCA5A5.toInt(), 0xE2EF4444.toInt(), 0xE8B91C1C.toInt(), 0xEE450A0A.toInt()),
            crestGlow = 0x5CFCA5A5,
            crestCore = 0xECFEF2F2.toInt(),
            bubbleRgb = 0xFECACA,
            boltGlow = 0x5CF87171,
            boltFill = 0xFFFECACA.toInt(),
            pillBg = 0x7A1C0507,
            pillStroke = 0x66FCA5A5,
            pillText = 0xFFFEE2E2.toInt(),
        )

        private val ORANGE = BatteryLiquidPalette(
            tierName = "orange",
            veilTop = 0x66090401,
            veilMid = 0x85180A03.toInt(),
            veilBottom = 0x9E2A1205.toInt(),
            glowColor = 0x00F97316,
            backWaveStops = intArrayOf(0x88FB923C.toInt(), 0xB8EA580C.toInt(), 0xCC7C2D12.toInt()),
            frontWaveStops = intArrayOf(0xDCFDBA74.toInt(), 0xE2F97316.toInt(), 0xE8C2410C.toInt(), 0xEE431407.toInt()),
            crestGlow = 0x5CFDBA74,
            crestCore = 0xECFFF7ED.toInt(),
            bubbleRgb = 0xFED7AA,
            boltGlow = 0x5CFB923C,
            boltFill = 0xFFFED7AA.toInt(),
            pillBg = 0x7A1E0B03,
            pillStroke = 0x66FDBA74,
            pillText = 0xFFFFEDD5.toInt(),
        )

        private val YELLOW = BatteryLiquidPalette(
            tierName = "yellow",
            veilTop = 0x66080701,
            veilMid = 0x85151103.toInt(),
            veilBottom = 0x9E261E04.toInt(),
            glowColor = 0x00EAB308,
            backWaveStops = intArrayOf(0x88FDE047.toInt(), 0xB8CA8A04.toInt(), 0xCC713F12.toInt()),
            frontWaveStops = intArrayOf(0xDCFEF08A.toInt(), 0xE2FACC15.toInt(), 0xE8A16207.toInt(), 0xEE422006.toInt()),
            crestGlow = 0x5CFEF08A,
            crestCore = 0xECFEFCE8.toInt(),
            bubbleRgb = 0xFEF9C3,
            boltGlow = 0x5CFDE047,
            boltFill = 0xFFFEF9C3.toInt(),
            pillBg = 0x7A1C1503,
            pillStroke = 0x66FEF08A,
            pillText = 0xFFFEF9C3.toInt(),
        )

        private val BLUE = BatteryLiquidPalette(
            tierName = "blue",
            veilTop = 0x6602050A,
            veilMid = 0x85040D1B.toInt(),
            veilBottom = 0x9E071730.toInt(),
            glowColor = 0x003B82F6,
            backWaveStops = intArrayOf(0x8860A5FA.toInt(), 0xB82563EB.toInt(), 0xCC1E3A8A.toInt()),
            frontWaveStops = intArrayOf(0xDC93C5FD.toInt(), 0xE23B82F6.toInt(), 0xE81D4ED8.toInt(), 0xEE172554.toInt()),
            crestGlow = 0x5C93C5FD,
            crestCore = 0xECEFF6FF.toInt(),
            bubbleRgb = 0xDBEAFE,
            boltGlow = 0x5C60A5FA,
            boltFill = 0xFFDBEAFE.toInt(),
            pillBg = 0x7A041024,
            pillStroke = 0x6693C5FD,
            pillText = 0xFFDBEAFE.toInt(),
        )

        private val GREEN = BatteryLiquidPalette(
            tierName = "green",
            veilTop = 0x66020805,
            veilMid = 0x8504120B.toInt(),
            veilBottom = 0x9E062114.toInt(),
            glowColor = 0x0010B981,
            backWaveStops = intArrayOf(0x8834D399.toInt(), 0xB8059669.toInt(), 0xCC022C22.toInt()),
            frontWaveStops = intArrayOf(0xD834D399.toInt(), 0xE010B981.toInt(), 0xE6047857.toInt(), 0xEB022C22.toInt()),
            crestGlow = 0x556EE7B7,
            crestCore = 0xE6A7F3D0.toInt(),
            bubbleRgb = 0xA7F3D0,
            boltGlow = 0x5534D399,
            boltFill = 0xFFA7F3D0.toInt(),
            pillBg = 0x7A02160D,
            pillStroke = 0x666EE7B7,
            pillText = 0xFFD1FAE5.toInt(),
        )

        fun forPercent(percent: Int): BatteryLiquidPalette {
            val p = percent.coerceIn(0, 100)
            return when {
                p <= 20 -> RED
                p <= 40 -> ORANGE
                p <= 70 -> YELLOW
                p <= 95 -> BLUE
                else -> GREEN
            }
        }
    }
}

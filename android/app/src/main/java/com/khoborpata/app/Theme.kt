package com.khoborpata.app

import android.graphics.Color

/**
 * খবরপাতা Material 3 design system — সব রঙ/আকার এখানকার token থেকে আসে।
 * কোনো পাতায় হার্ডকোড রঙ বসবে না; Light / Dark / Sepia তিন থিমই একই token নাম ব্যবহার করে।
 */
data class ColorTokens(
    val primary: Int, val onPrimary: Int, val primaryContainer: Int, val onPrimaryContainer: Int,
    val secondary: Int, val onSecondary: Int, val secondaryContainer: Int, val onSecondaryContainer: Int,
    val tertiary: Int, val onTertiary: Int, val tertiaryContainer: Int, val onTertiaryContainer: Int,
    val background: Int, val surface: Int,
    val surfaceContainerLow: Int, val surfaceContainer: Int, val surfaceContainerHigh: Int,
    val onSurface: Int, val onSurfaceVariant: Int,
    val outline: Int, val outlineVariant: Int,
    val inverseSurface: Int, val inverseOnSurface: Int,
    val error: Int,
    /** পত্রিকা অনুযায়ী ছোট accent — সবসময় এই token তালিকা থেকে, পাতায় হার্ডকোড নয় */
    val sourceAccents: List<Int>
)

private fun hex(s: String): Int = Color.parseColor(s)

object Themes {
    val light = ColorTokens(
        primary = hex("#0B4F8C"), onPrimary = hex("#FFFFFF"),
        primaryContainer = hex("#D6E6F5"), onPrimaryContainer = hex("#0A2E4F"),
        secondary = hex("#B3261E"), onSecondary = hex("#FFFFFF"), secondaryContainer = hex("#F9DEDC"), onSecondaryContainer = hex("#5F1410"),
        tertiary = hex("#7A5600"), onTertiary = hex("#FFFFFF"), tertiaryContainer = hex("#F5E3B8"), onTertiaryContainer = hex("#4A3400"),
        background = hex("#F7F9FC"), surface = hex("#FFFFFF"),
        surfaceContainerLow = hex("#F1F4F9"), surfaceContainer = hex("#E9EEF5"), surfaceContainerHigh = hex("#DFE6F0"),
        onSurface = hex("#171C24"), onSurfaceVariant = hex("#5A6472"),
        outline = hex("#C3CCD8"), outlineVariant = hex("#DCE3EC"),
        inverseSurface = hex("#232B36"), inverseOnSurface = hex("#EDF2F8"),
        error = hex("#B3261E"),
        sourceAccents = listOf(hex("#0B4F8C"), hex("#B3261E"), hex("#8A6100"), hex("#146B4A"), hex("#6B3FA0"), hex("#9A3412"))
    )
    val dark = ColorTokens(
        primary = hex("#9CC8F5"), onPrimary = hex("#0A2E4F"),
        primaryContainer = hex("#174A73"), onPrimaryContainer = hex("#D6E6F5"),
        secondary = hex("#F2B8B5"), onSecondary = hex("#5F1410"), secondaryContainer = hex("#6E211C"), onSecondaryContainer = hex("#F9DEDC"),
        tertiary = hex("#E3C078"), onTertiary = hex("#3B2A00"), tertiaryContainer = hex("#5A4300"), onTertiaryContainer = hex("#F5E3B8"),
        background = hex("#0E141C"), surface = hex("#141C26"),
        surfaceContainerLow = hex("#1A2431"), surfaceContainer = hex("#212E3E"), surfaceContainerHigh = hex("#2A3A4E"),
        onSurface = hex("#E6EDF5"), onSurfaceVariant = hex("#A8B4C2"),
        outline = hex("#3A4757"), outlineVariant = hex("#2C3949"),
        inverseSurface = hex("#E6EDF5"), inverseOnSurface = hex("#1B2634"),
        error = hex("#F2B8B5"),
        sourceAccents = listOf(hex("#9CC8F5"), hex("#F2B8B5"), hex("#E3C078"), hex("#7FD1AE"), hex("#C4A7E7"), hex("#F0A37E"))
    )
    val sepia = ColorTokens(
        primary = hex("#7A4B12"), onPrimary = hex("#FFFFFF"),
        primaryContainer = hex("#F0DFC0"), onPrimaryContainer = hex("#4A2E08"),
        secondary = hex("#A63A2E"), onSecondary = hex("#FFFFFF"), secondaryContainer = hex("#F3D9D2"), onSecondaryContainer = hex("#5F2018"),
        tertiary = hex("#7A5600"), onTertiary = hex("#FFFFFF"), tertiaryContainer = hex("#F5E3B8"), onTertiaryContainer = hex("#4A3400"),
        background = hex("#F6EEDD"), surface = hex("#FBF5E8"),
        surfaceContainerLow = hex("#F3E9D2"), surfaceContainer = hex("#EBDCBE"), surfaceContainerHigh = hex("#E0CDA6"),
        onSurface = hex("#3B2F1E"), onSurfaceVariant = hex("#66573D"),
        outline = hex("#C9B183"), outlineVariant = hex("#DECDAC"),
        inverseSurface = hex("#3B2F1E"), inverseOnSurface = hex("#F6EEDD"),
        error = hex("#A63A2E"),
        sourceAccents = listOf(hex("#7A4B12"), hex("#A63A2E"), hex("#8A6100"), hex("#4F621F"), hex("#6B3FA0"), hex("#8C4A1F"))
    )

    fun of(name: String): ColorTokens = when (name) {
        "dark" -> dark
        "sepia" -> sepia
        else -> light
    }

    /** "system" পছন্দ: ফোনের dark mode অনুসরণ (systemDark = uiMode night)। */
    fun of(name: String, systemDark: Boolean): ColorTokens = when (name) {
        "system" -> if (systemDark) dark else light
        else -> of(name)
    }

    fun label(name: String): String = when (name) {
        "dark" -> "ডার্ক"
        "sepia" -> "সেপিয়া"
        "system" -> "ফোনের সঙ্গে মিলিয়ে"
        else -> "লাইট"
    }
}

/** Typography scale (sp) — বাংলা পাঠযোগ্যতার জন্য body-তে বেশি line-height। */
object Type {
    const val headlineLarge = 28f
    const val headlineMedium = 24f
    const val titleLarge = 20f
    const val titleMedium = 16f
    const val titleSmall = 14f
    const val bodyLarge = 16f
    const val bodyMedium = 14f
    const val bodySmall = 13f
    const val labelLarge = 14f
    const val labelMedium = 12f
    const val labelSmall = 11.5f
}

/** Shape radius (dp) */
object Shape {
    const val xs = 8
    const val sm = 12
    const val md = 16
    const val lg = 20
    const val xl = 28
    const val full = 999
}

/** Spacing (dp) */
object Space {
    const val xs = 4
    const val sm = 8
    const val md = 12
    const val lg = 16
    const val xl = 20
    const val xxl = 24
    const val xxxl = 32
    const val screenPadding = 16
}

/** দুই token রঙের মিশ্রণ (gradient-এর দ্বিতীয় প্রান্তের জন্য)। ratio 0 = a, 1 = b। */
fun blendColor(a: Int, b: Int, ratio: Float): Int {
    val r = ratio.coerceIn(0f, 1f)
    fun mix(x: Int, y: Int) = (x + (y - x) * r).toInt()
    return Color.argb(
        mix(Color.alpha(a), Color.alpha(b)), mix(Color.red(a), Color.red(b)),
        mix(Color.green(a), Color.green(b)), mix(Color.blue(a), Color.blue(b))
    )
}

/** Token রঙে alpha বসানো (glass/translucent bar-এর জন্য)। */
fun withAlpha(color: Int, alpha: Int): Int =
    Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

/** থিমটি গাঢ় কিনা (status/nav bar আইকনের রঙ ঠিক করতে) — token থেকেই হিসাব। */
fun ColorTokens.isDark(): Boolean {
    fun lum(c: Int): Double {
        fun ch(v: Int): Double { val x = v / 255.0; return if (x <= 0.03928) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
    }
    return lum(background) < 0.18
}

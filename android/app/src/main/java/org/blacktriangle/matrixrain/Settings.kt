// SPDX-License-Identifier: GPL-3.0-or-later
package org.blacktriangle.matrixrain

import android.content.Context
import android.graphics.Color

/** Persisted settings — Android equivalent of the Mac/Windows
 * ~/.config/matrix-rain/config.toml + settings_gui.py, just backed by
 * SharedPreferences instead of a TOML file (more idiomatic on Android, no
 * file-format parsing needed). Read once in MatrixRenderer.onSurfaceCreated,
 * re-read on refresh() after returning from SettingsActivity. */

private const val PREFS_NAME = "matrixrain_settings"

val PALETTE_PRESETS: Map<String, List<FloatArray>> = mapOf(
    "classic-green" to listOf(
        floatArrayOf(0.00f, 0.000f, 0.000f, 0.000f),
        floatArrayOf(0.20f, 0.092f, 0.380f, 0.020f),
        floatArrayOf(0.70f, 0.538f, 0.970f, 0.430f),
        floatArrayOf(0.80f, 0.692f, 0.980f, 0.620f),
    ),
    "amber" to listOf(
        floatArrayOf(0.00f, 0.000f, 0.000f, 0.000f),
        floatArrayOf(0.25f, 0.180f, 0.090f, 0.000f),
        floatArrayOf(0.60f, 0.620f, 0.330f, 0.020f),
        floatArrayOf(1.00f, 1.000f, 0.780f, 0.290f),
    ),
    "ice-blue" to listOf(
        floatArrayOf(0.00f, 0.000f, 0.000f, 0.000f),
        floatArrayOf(0.25f, 0.020f, 0.090f, 0.180f),
        floatArrayOf(0.60f, 0.080f, 0.380f, 0.620f),
        floatArrayOf(1.00f, 0.560f, 0.870f, 1.000f),
    ),
    "red" to listOf(
        floatArrayOf(0.00f, 0.000f, 0.000f, 0.000f),
        floatArrayOf(0.25f, 0.160f, 0.010f, 0.010f),
        floatArrayOf(0.60f, 0.560f, 0.060f, 0.060f),
        floatArrayOf(1.00f, 1.000f, 0.420f, 0.380f),
    ),
)
val PALETTE_PRESET_NAMES: List<String> = PALETTE_PRESETS.keys.toList()

// "custom" is a 5th, synthetic palette — see customRainStops() below — not a
// fixed gradient in PALETTE_PRESETS. Spinners iterate this list, not the map's
// keys directly, so "custom" shows up alongside the 4 built-in presets.
val PALETTE_NAMES: List<String> = PALETTE_PRESET_NAMES + "custom"

/** Builds a 4-stop gradient for a custom rain color: reuses classic-green's
 * brightness/saturation curve (same "shape" as the built-in presets) but with
 * the hue swapped for whatever the user picked on the color wheel. Mirrors
 * settings_gui.py's _custom_rain_stops() on the Mac/Windows side. */
fun customRainStops(color: Int): List<FloatArray> {
    val targetHsv = FloatArray(3)
    Color.colorToHSV(color, targetHsv)
    val targetHue = targetHsv[0]
    // White/grey/black (wheel center, or typed into the hex field) has no
    // defined hue — Color.colorToHSV reports 0f ("red") for it, which would
    // silently turn an achromatic pick into a red gradient. Render those as
    // grayscale instead, matching classic-green's own brightness curve with
    // no color cast. Mirrors settings_gui.py's _custom_rain_stops().
    val achromatic = targetHsv[1] < 0.05f
    return PALETTE_PRESETS.getValue("classic-green").map { stop ->
        val stopColor = Color.rgb(
            (stop[1] * 255).toInt().coerceIn(0, 255),
            (stop[2] * 255).toInt().coerceIn(0, 255),
            (stop[3] * 255).toInt().coerceIn(0, 255))
        val hsv = FloatArray(3)
        Color.colorToHSV(stopColor, hsv)
        val remapped = if (achromatic) Color.HSVToColor(floatArrayOf(0f, 0f, hsv[2]))
                       else Color.HSVToColor(floatArrayOf(targetHue, hsv[1], hsv[2]))
        floatArrayOf(stop[0], Color.red(remapped) / 255f, Color.green(remapped) / 255f, Color.blue(remapped) / 255f)
    }
}

/** Resolves a palette name (one of PALETTE_NAMES) to its gradient stops,
 * generating the "custom" one on the fly from rainCustomColor. */
fun stopsForPalette(paletteName: String, rainCustomColor: Int): List<FloatArray> =
    if (paletteName == "custom") customRainStops(rainCustomColor)
    else PALETTE_PRESETS[paletteName] ?: PALETTE_PRESETS.getValue("classic-green")

// A preset's brightest gradient stop trends toward pale/near-white (it's meant
// to read as "glow", not as flat text color) — amber's is washed-out enough
// that revealed headlines looked less punchy than the old fixed default, so
// it keeps that original color instead of its gradient's top stop. Mirrors
// engine.py's TEXT_HERO_OVERRIDES on the Mac/Windows side. Only amber has
// been reported as needing this; classic-green/ice-blue/red still derive
// from their own top stop.
val TEXT_HERO_OVERRIDES: Map<String, Int> = mapOf("amber" to 0xFFD96B0D.toInt())

/** The color used for settled headline text, given [textColorMode]: "auto"
 * (match the rain's current palette), one of PALETTE_PRESET_NAMES (independent
 * of the rain's own palette), or a raw fallback for anything else ("custom" is
 * handled separately in MatrixRenderer via the fixed textColor int). */
fun paletteHeroColor(paletteName: String, rainCustomColor: Int): FloatArray {
    TEXT_HERO_OVERRIDES[paletteName]?.let {
        return floatArrayOf(Color.red(it) / 255f, Color.green(it) / 255f, Color.blue(it) / 255f)
    }
    val stops = stopsForPalette(paletteName, rainCustomColor)
    val last = stops.last()
    return floatArrayOf(last[1], last[2], last[3])
}

const val TEXT_COLOR_MODE_AUTO = "auto"
const val TEXT_COLOR_MODE_CUSTOM = "custom"
// Dropdown order for SettingsActivity's Spinner: value, then its Russian label.
val TEXT_COLOR_MODES: List<String> = listOf(TEXT_COLOR_MODE_AUTO) + PALETTE_PRESET_NAMES + TEXT_COLOR_MODE_CUSTOM
val TEXT_COLOR_MODE_LABELS: List<String> =
    listOf("Авто (как дождь)", "Classic Green", "Amber", "Ice Blue", "Red", "Свой цвет (колесо)")

// Color of settled (decoded) headline text — used only when textColorMode ==
// "custom". Same as [palette] text_color on the Mac/Windows side. Default
// matches desktop's default.toml (0.85, 0.42, 0.05 -> dark orange).
const val DEFAULT_TEXT_COLOR = 0xFFD96B0D.toInt()

// Default rain color when paletteName == "custom" and nothing's been picked
// yet — an arbitrary green, close to classic-green's own hero color.
const val DEFAULT_RAIN_CUSTOM_COLOR = 0xFFB0FA9E.toInt()

// Starter set the quotes field ships with — editable in Settings, not baked
// into the renderer. One quote per line.
const val DEFAULT_QUOTES = """WAKE UP, NEO
THE MATRIX HAS YOU
FOLLOW THE WHITE RABBIT
KNOCK, KNOCK, NEO
THERE IS NO SPOON
FREE YOUR MIND
I KNOW KUNG FU
WELCOME TO THE REAL WORLD
NEVER SEND A HUMAN TO DO A MACHINE'S JOB
UNFORTUNATELY, NO ONE CAN BE TOLD WHAT THE MATRIX IS
I CAN ONLY SHOW YOU THE DOOR
WHAT IS REAL?
THERE IS NO FATE BUT WHAT WE MAKE
DODGE THIS
KILL ALL HUMANS
УБИТЬ ВСЕХ ЧЕЛОВЕКОВ
BITE MY SHINY METAL ASS
GOOD NEWS, EVERYONE!
SHUT UP AND TAKE MY MONEY
WHY NOT ZOIDBERG?
МЕНЯ ВЕЧЕРАМИ ИСПОЛЬЗУЮТ КАК ВИБРАТОР - SOS!"""

// Same public feeds as the desktop side's [ingest] defaults (config/default.toml)
// — safe to ship in a shared APK, no personal data. One per line in Settings.
const val DEFAULT_RSS_FEEDS = """https://feeds.bbci.co.uk/news/world/rss.xml
https://lenta.ru/rss"""

data class MatrixSettings(
    val horizontal: Boolean,
    val animationSpeed: Float,
    val cellSize: Float,
    val paletteName: String,
    val bloomStrength: Float,
    val quotes: List<String>,
    val textColor: Int,
    val textColorMode: String,
    val rainCustomColor: Int,
    val rssFeeds: List<String>,
    val headlinesAutoUpdate: Boolean,
    // Optional headline relay (a small server you run yourself — see
    // HeadlineFetcher). This app never talks to any messaging service
    // directly. Empty by default for every install, including a shared
    // APK; filled in by hand only on a device you control.
    val relayServerUrl: String,
    val relayServerPassphrase: String,
    // Managed from this device via HeadlineFetcher.pushChannels() (POST
    // /channels on the relay) — the relay's own config file is never edited
    // by hand once this is set up.
    val relayChannels: List<String>,
) {
    companion object {
        fun load(context: Context): MatrixSettings {
            val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val quotesRaw = p.getString("quotes", DEFAULT_QUOTES) ?: DEFAULT_QUOTES
            val rssRaw = p.getString("rss_feeds", DEFAULT_RSS_FEEDS) ?: DEFAULT_RSS_FEEDS
            return MatrixSettings(
                horizontal = p.getBoolean("horizontal", false),
                animationSpeed = p.getFloat("speed", 1.0f),
                cellSize = p.getFloat("cell_size", 20f),
                paletteName = p.getString("palette", "classic-green") ?: "classic-green",
                bloomStrength = p.getFloat("bloom_strength", 0.7f),
                quotes = quotesRaw.lines().map { it.trim() }.filter { it.isNotEmpty() },
                textColor = p.getInt("text_color", DEFAULT_TEXT_COLOR),
                // Back-compat: an install from before the color-wheel UI only has the
                // older "text_color_auto" boolean, no "text_color_mode" string yet.
                textColorMode = p.getString("text_color_mode", null)
                    ?: if (!p.contains("text_color_auto")) TEXT_COLOR_MODE_AUTO
                       else if (p.getBoolean("text_color_auto", true)) TEXT_COLOR_MODE_AUTO else TEXT_COLOR_MODE_CUSTOM,
                rainCustomColor = p.getInt("rain_custom_color", DEFAULT_RAIN_CUSTOM_COLOR),
                rssFeeds = rssRaw.lines().map { it.trim() }.filter { it.isNotEmpty() },
                headlinesAutoUpdate = p.getBoolean("headlines_auto_update", true),
                relayServerUrl = p.getString("relay_server_url", "") ?: "",
                relayServerPassphrase = p.getString("relay_server_passphrase", "") ?: "",
                relayChannels = (p.getString("relay_channels", "") ?: "")
                    .lines().map { it.trim() }.filter { it.isNotEmpty() },
            )
        }
    }

    fun save(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("horizontal", horizontal)
            .putFloat("speed", animationSpeed)
            .putFloat("cell_size", cellSize)
            .putString("palette", paletteName)
            .putFloat("bloom_strength", bloomStrength)
            .putString("quotes", quotes.joinToString("\n"))
            .putInt("text_color", textColor)
            .putString("text_color_mode", textColorMode)
            .putInt("rain_custom_color", rainCustomColor)
            .putString("rss_feeds", rssFeeds.joinToString("\n"))
            .putBoolean("headlines_auto_update", headlinesAutoUpdate)
            .putString("relay_server_url", relayServerUrl)
            .putString("relay_server_passphrase", relayServerPassphrase)
            .putString("relay_channels", relayChannels.joinToString("\n"))
            .apply()
    }
}

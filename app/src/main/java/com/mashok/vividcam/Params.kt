package com.mashok.vividcam

import android.content.Context
import org.json.JSONObject

/** Every adjustable control. Values are stored on the slider scale (min..max). */
enum class P(val label: String, val min: Int, val max: Int, val section: String) {
    MATCH("Copied look strength", 0, 100, "Match"),
    MATCH_BG_ONLY("Keep subject natural (copied look on background only)", 0, 100, "Match"),
    LOOK_SUBJ_ONLY("Vivid look on subject only (plain background)", 0, 100, "Match"),
    VIVID("Vivid strength", 0, 100, "Base"),
    SMART_LIGHT("Bright-light protection", 0, 100, "Base"),
    AUTO_LIGHT("Auto light (photos)", 0, 100, "Base"),
    YELLOW("Yellow tone (greenish)", 0, 100, "Base"),
    OLIVE("Olive cast", 0, 100, "Base"),
    EXPOSURE("Exposure", -100, 100, "Light"),
    BRILLIANCE("Brilliance", -100, 100, "Light"),
    HIGHLIGHTS("Highlights", -100, 100, "Light"),
    SHADOWS("Shadows", -100, 100, "Light"),
    CONTRAST("Contrast", -100, 100, "Light"),
    BRIGHTNESS("Brightness", -100, 100, "Light"),
    BLACK_POINT("Black point", -100, 100, "Light"),
    SATURATION("Saturation", -100, 100, "Color"),
    VIBRANCE("Vibrance", -100, 100, "Color"),
    WARMTH("Warmth", -100, 100, "Color"),
    TINT("Tint", -100, 100, "Color"),
    SHARPNESS("Sharpness", 0, 100, "Detail"),
    DEFINITION("Definition", 0, 100, "Detail"),
    VIGNETTE("Vignette", 0, 100, "Cinematic"),
    FADE("Fade (film blacks)", 0, 100, "Cinematic"),
    BLOOM("Bloom (soft glow)", 0, 100, "Cinematic"),
    HALATION("Halation (film red glow)", 0, 100, "Cinematic"),
    GRAIN("Film grain", 0, 100, "Cinematic"),
    LETTERBOX("Cinema bars 2.39:1", 0, 100, "Cinematic"),
    // --- AI layers (photos): the subject and background are found automatically
    SUBJ_LIGHT("Subject light", -100, 100, "Subject"),
    SUBJ_SAT("Subject colour", -100, 100, "Subject"),
    SUBJ_WARMTH("Subject warmth", -100, 100, "Subject"),
    SUBJ_CLARITY("Subject clarity", 0, 100, "Subject"),
    FACE_LIGHT("Face light", -100, 100, "Subject"),
    FACE_WARMTH("Face warmth", -100, 100, "Subject"),
    FACE_SMOOTH("Skin smoothing", 0, 100, "Subject"),
    HAIR_LIGHT("Hair light", -100, 100, "Subject"),
    CLOTH_LIGHT("Clothes light", -100, 100, "Subject"),
    CLOTH_SAT("Clothes colour", -100, 100, "Subject"),
    BG_LIGHT("Background light", -100, 100, "Background"),
    BG_SAT("Background colour", -100, 100, "Background"),
    BG_WARMTH("Background warmth", -100, 100, "Background"),
    BG_BLUR("Background blur (DoF)", 0, 100, "Background"),
    BG_DEPTH("Depth falloff (far = blurrier)", 0, 100, "Background"),
    BG_NOISE("Background grain", 0, 100, "Background");
}

class Params(val v: FloatArray = FloatArray(P.values().size)) {
    operator fun get(p: P) = v[p.ordinal]
    operator fun set(p: P, value: Float) { v[p.ordinal] = value }
    /** Slider value / 100. */
    fun g(p: P) = v[p.ordinal] / 100f
    fun copy() = Params(v.copyOf())

    fun toJson(): JSONObject = JSONObject().apply { P.values().forEach { put(it.name, v[it.ordinal].toDouble()) } }

    companion object {
        fun of(map: Map<P, Int>): Params {
            val p = Params()
            p[P.VIVID] = 100f; p[P.AUTO_LIGHT] = 100f; p[P.SMART_LIGHT] = 100f
            map.forEach { (k, value) -> p[k] = value.toFloat() }
            return p
        }
        fun fromJson(o: JSONObject): Params {
            val p = Params()
            P.values().forEach { if (o.has(it.name)) p[it] = o.getDouble(it.name).toFloat() }
            return p
        }
    }
}

object Presets {
    /** Built-in looks. "Shop" is the default (closest to Mashok's iPhone reference). */
    val builtIn: LinkedHashMap<String, Params> = linkedMapOf(
        "Original" to Params(),
        "Shop (default)" to Params.of(mapOf(
            P.EXPOSURE to -7, P.BRILLIANCE to 54, P.HIGHLIGHTS to -86, P.SHADOWS to -100, P.CONTRAST to -19,
            P.BRIGHTNESS to 21, P.BLACK_POINT to 3, P.SATURATION to 40, P.VIBRANCE to 19, P.WARMTH to -22,
            P.TINT to -12, P.DEFINITION to 64, P.VIGNETTE to 97)),
        "Mirror" to Params.of(mapOf(
            P.BRILLIANCE to 61, P.HIGHLIGHTS to -19, P.SHADOWS to -100, P.BLACK_POINT to 17, P.SATURATION to 21,
            P.VIBRANCE to 83, P.WARMTH to -28, P.TINT to -9, P.DEFINITION to 85, P.VIGNETTE to 100)),
        "Greenish Gold" to Params.of(mapOf(
            P.YELLOW to 100, P.OLIVE to 100, P.BRILLIANCE to 30, P.HIGHLIGHTS to -20, P.SHADOWS to 10, P.CONTRAST to 25,
            P.BRIGHTNESS to 10, P.BLACK_POINT to 18, P.SATURATION to -5, P.VIBRANCE to 30, P.SHARPNESS to 45,
            P.DEFINITION to 45, P.VIGNETTE to 75)),
        "Cinematic" to Params.of(mapOf(
            P.YELLOW to 50, P.OLIVE to 50, P.BRILLIANCE to 35, P.HIGHLIGHTS to -30, P.SHADOWS to 15, P.CONTRAST to 20,
            P.BLACK_POINT to 15, P.VIBRANCE to 30, P.WARMTH to -8, P.DEFINITION to 50, P.VIGNETTE to 70,
            P.FADE to 15, P.BLOOM to 25, P.GRAIN to 20)),
        "Film (iPhone cinema)" to Params.of(mapOf(
            P.YELLOW to 40, P.BRILLIANCE to 25, P.HIGHLIGHTS to -40, P.SHADOWS to 10, P.CONTRAST to 15, P.BLACK_POINT to 10,
            P.SATURATION to -10, P.VIBRANCE to 25, P.WARMTH to 5, P.DEFINITION to 35, P.VIGNETTE to 60, P.FADE to 30,
            P.BLOOM to 35, P.HALATION to 45, P.GRAIN to 35, P.LETTERBOX to 100)),
        "Rich Contrast" to Params.of(mapOf(
            P.BRILLIANCE to 20, P.HIGHLIGHTS to -25, P.SHADOWS to -30, P.CONTRAST to 40, P.BLACK_POINT to 25,
            P.SATURATION to 10, P.VIBRANCE to 25, P.DEFINITION to 40, P.VIGNETTE to 50)),
        "Gold" to Params.of(mapOf(
            P.YELLOW to 60, P.BRILLIANCE to 30, P.HIGHLIGHTS to -30, P.CONTRAST to 10, P.BLACK_POINT to 10,
            P.VIBRANCE to 30, P.WARMTH to 25, P.TINT to 5, P.DEFINITION to 30, P.VIGNETTE to 40, P.BLOOM to 20)),
        "Cool Rose" to Params.of(mapOf(
            P.BRILLIANCE to 25, P.HIGHLIGHTS to -30, P.CONTRAST to 5, P.SATURATION to -10, P.VIBRANCE to 20,
            P.WARMTH to -30, P.TINT to 25, P.DEFINITION to 25, P.VIGNETTE to 40, P.FADE to 10)),
        "Night Cinema" to Params.of(mapOf(
            P.EXPOSURE to -10, P.HIGHLIGHTS to -40, P.SHADOWS to -20, P.CONTRAST to 15, P.BLACK_POINT to 20,
            P.SATURATION to -25, P.VIBRANCE to 10, P.WARMTH to 10, P.DEFINITION to 30, P.VIGNETTE to 90, P.FADE to 15,
            P.BLOOM to 40, P.GRAIN to 30)),
        "Tutorial 1" to Params.of(mapOf(
            P.EXPOSURE to -8, P.HIGHLIGHTS to -52, P.SHADOWS to 48, P.CONTRAST to -54, P.SATURATION to 15,
            P.VIBRANCE to 38, P.WARMTH to -17, P.TINT to 10, P.SHARPNESS to 34, P.DEFINITION to 34)),
        "Tutorial 2" to Params.of(mapOf(
            P.BRILLIANCE to 42, P.HIGHLIGHTS to -30, P.SHADOWS to 12, P.CONTRAST to -32, P.BRIGHTNESS to 10,
            P.BLACK_POINT to 14, P.SATURATION to -13, P.VIBRANCE to 32, P.WARMTH to -27, P.TINT to 9, P.VIGNETTE to 100)),
        "Plain Vivid" to Params.of(emptyMap()),
        "Portrait DoF" to Params.of(mapOf(
            P.EXPOSURE to -7, P.BRILLIANCE to 54, P.HIGHLIGHTS to -86, P.SHADOWS to -100, P.CONTRAST to -19,
            P.BRIGHTNESS to 21, P.BLACK_POINT to 3, P.SATURATION to 40, P.VIBRANCE to 19, P.WARMTH to -22,
            P.TINT to -12, P.DEFINITION to 64, P.VIGNETTE to 97,
            P.SUBJ_LIGHT to 8, P.SUBJ_CLARITY to 30, P.FACE_SMOOTH to 25, P.BG_LIGHT to -15, P.BG_SAT to -15,
            P.BG_BLUR to 55, P.BG_DEPTH to 60)),
    )

    private const val PREFS = "vividcam_presets"

    fun saved(ctx: Context): Map<String, Params> {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return sp.all.mapNotNull { (k, v) ->
            runCatching { k to Params.fromJson(JSONObject(v as String)) }.getOrNull()
        }.toMap()
    }

    fun save(ctx: Context, name: String, p: Params) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(name, p.toJson().toString()).apply()
    }

    fun all(ctx: Context): LinkedHashMap<String, Params> {
        val m = LinkedHashMap(builtIn)
        saved(ctx).forEach { (k, v) -> m["★ $k"] = v }
        return m
    }

    fun default(): Params = builtIn["Shop (default)"]!!.copy()
    fun original(): Params = Params()

    /** Start mode chosen on the home screen: true = start with no filter (edit from scratch). */
    fun startFromScratch(ctx: Context) = ctx.getSharedPreferences("vividcam_settings", Context.MODE_PRIVATE).getBoolean("scratch", false)
    fun setStartFromScratch(ctx: Context, v: Boolean) =
        ctx.getSharedPreferences("vividcam_settings", Context.MODE_PRIVATE).edit().putBoolean("scratch", v).apply()
    fun start(ctx: Context): Params = if (startFromScratch(ctx)) original() else default()
}

/** Constants of the Vivid filter, measured from Mashok's iPhone screenshots. */
object VividModel {
    // luminance curve, polynomial high->low power (x^5 .. x^0)
    val curve = floatArrayOf(3.45479f, -3.49749f, -3.09746f, 3.51061f, 0.63686f, 0.00484f)
    const val SAT0 = 1.521f; const val SAT_L = -0.1807f; const val VIB = -0.0701f
    val mid = floatArrayOf(-0.1031f, -0.0906f, -0.0968f)
}

package io.github.antonmareo10.climbscape.data

import android.content.Context
import org.json.JSONObject

/** One sample of the climb every ~100 m: distance (m), elevation (m), local grade (%), model-space point. */
data class ProfilePoint(val d: Float, val e: Float, val g: Float, val x: Float, val y: Float, val z: Float)

data class KmMarker(val km: Int, val x: Float, val y: Float, val z: Float, val nextKmGrade: Float)

data class GradeClass(val max: Float?, val r: Float, val g: Float, val b: Float, val label: String)

data class Climb(
    val id: String,
    val name: String,
    val region: String,
    val country: String,
    val lengthM: Float,
    val startElevM: Float,
    val summitElevM: Float,
    val netGainM: Float,
    val avgGradePct: Float,
    val max1kmPct: Float,
    val max100mPct: Float,
    /** Metres of the real world per model unit (the terrain square is 1 model unit wide). */
    val scaleM: Float,
    val profile: List<ProfilePoint>,
    val kmMarkers: List<KmMarker>,
    val gradeClasses: List<GradeClass>,
    val sources: Map<String, String>,
    /** Coarse heightfield (model units), n x n samples over x,z in [-0.5, 0.5], row-major from north-west. */
    val heightfieldN: Int,
    val heightfield: FloatArray,
) {
    /** Highest terrain sample above the relief base, in model units (1.0 = longest horizontal side). */
    val reliefTop: Float = heightfield.maxOrNull()?.takeIf { it > 0f } ?: 0.2f

    /**
     * Yaw (degrees) that turns the relief's lowest edge towards the viewer, so high ridges sit at the back instead of
     * hiding the road. Rotation about +Y: 0 shows the south edge in front, 90 the west, 180 the north, -90 the east.
     */
    val viewYaw: Float = run {
        val n = heightfieldN
        if (n < 2 || heightfield.size < n * n) return@run 0f
        fun edge(index: (Int) -> Int) = (0 until n).map { heightfield[index(it)] }.average()
        listOf(
            0f to edge { (n - 1) * n + it },   // south row
            90f to edge { it * n },            // west column
            180f to edge { it },               // north row
            -90f to edge { it * n + n - 1 },   // east column
        ).minBy { it.second }.first
    }

    fun gradeClassIndex(grade: Float): Int {
        gradeClasses.forEachIndexed { i, c -> if (c.max == null || grade < c.max) return i }
        return gradeClasses.lastIndex
    }

    /** Distance along the climb of the profile point closest (in plan view) to a model-space x,z. */
    fun nearestDistance(x: Float, z: Float): Float =
        profile.minBy { (it.x - x) * (it.x - x) + (it.z - z) * (it.z - z) }.d

    /**
     * Gradient (%) of the road over the next [windowM] metres from [distanceM] (the last [windowM] at the summit).
     * Reads better on the HUD than the smoothed point grade, which can show a small dip at the very start.
     */
    fun gradeAhead(distanceM: Float, windowM: Float = 100f): Float {
        val w = minOf(windowM, lengthM)
        val a = distanceM.coerceIn(0f, lengthM - w)
        return (sampleAt(a + w).e - sampleAt(a).e) / w * 100f
    }

    /** Interpolated profile state at a distance along the climb. */
    fun sampleAt(distanceM: Float): ProfilePoint {
        val d = distanceM.coerceIn(0f, lengthM)
        var i = profile.binarySearchBy(d) { it.d }
        if (i >= 0) return profile[i]
        i = -i - 1
        if (i <= 0) return profile.first()
        if (i >= profile.size) return profile.last()
        val a = profile[i - 1]
        val b = profile[i]
        val t = (d - a.d) / (b.d - a.d)
        fun lerp(u: Float, v: Float) = u + (v - u) * t
        return ProfilePoint(d, lerp(a.e, b.e), a.g, lerp(a.x, b.x), lerp(a.y, b.y), lerp(a.z, b.z))
    }
}

object ClimbRepository {
    val ids = listOf("angliru", "covadonga", "alpe-dhuez", "ventoux", "tourmalet", "stelvio")
    private val cache = HashMap<String, Climb>()

    @Synchronized
    fun get(context: Context, id: String): Climb =
        cache.getOrPut(id) { parse(context.assets.open("climbs/$id/climb.json").bufferedReader().use { it.readText() }) }

    fun all(context: Context): List<Climb> = ids.map { get(context, it) }

    private fun parse(text: String): Climb {
        val o = JSONObject(text)
        val prof = o.getJSONArray("profile")
        val profile = (0 until prof.length()).map { i ->
            val p = prof.getJSONObject(i)
            val xyz = p.getJSONArray("p")
            ProfilePoint(
                p.getDouble("d").toFloat(), p.getDouble("e").toFloat(), p.getDouble("g").toFloat(),
                xyz.getDouble(0).toFloat(), xyz.getDouble(1).toFloat(), xyz.getDouble(2).toFloat(),
            )
        }
        val kms = o.getJSONArray("km_markers")
        val kmMarkers = (0 until kms.length()).map { i ->
            val k = kms.getJSONObject(i)
            val xyz = k.getJSONArray("p")
            KmMarker(
                k.getInt("km"), xyz.getDouble(0).toFloat(), xyz.getDouble(1).toFloat(), xyz.getDouble(2).toFloat(),
                k.getDouble("next_km_grade").toFloat(),
            )
        }
        val gc = o.getJSONArray("grade_classes")
        val classes = (0 until gc.length()).map { i ->
            val c = gc.getJSONObject(i)
            val rgb = c.getJSONArray("rgb")
            GradeClass(
                if (c.isNull("max")) null else c.getDouble("max").toFloat(),
                rgb.getDouble(0).toFloat(), rgb.getDouble(1).toFloat(), rgb.getDouble(2).toFloat(),
                c.getString("label"),
            )
        }
        val hfo = o.getJSONObject("heightfield")
        val hfa = hfo.getJSONArray("h")
        val hf = FloatArray(hfa.length()) { hfa.getDouble(it).toFloat() }
        val src = o.getJSONObject("sources")
        val model = o.getJSONObject("model")
        return Climb(
            id = o.getString("id"),
            name = o.getString("name"),
            region = o.getString("region"),
            country = o.getString("country"),
            lengthM = o.getDouble("length_m").toFloat(),
            startElevM = o.getDouble("start_elev_m").toFloat(),
            summitElevM = o.getDouble("summit_elev_m").toFloat(),
            netGainM = o.getDouble("net_gain_m").toFloat(),
            avgGradePct = o.getDouble("avg_grade_pct").toFloat(),
            max1kmPct = o.getDouble("max_1km_grade_pct").toFloat(),
            max100mPct = o.getDouble("max_100m_grade_pct").toFloat(),
            scaleM = model.getDouble("scale_m").toFloat(),
            profile = profile,
            kmMarkers = kmMarkers,
            gradeClasses = classes,
            sources = src.keys().asSequence().associateWith { src.getString(it) },
            heightfieldN = hfo.getInt("n"),
            heightfield = hf,
        )
    }
}

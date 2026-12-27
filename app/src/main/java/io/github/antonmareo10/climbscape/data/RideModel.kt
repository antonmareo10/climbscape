package io.github.antonmareo10.climbscape.data

import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Steady-state cycling power model (gravity + rolling resistance + aerodynamic drag),
 * solved for speed on every ~100 m segment of the climb.
 *
 * P * eta = v * m * g * (sin(theta) + Crr * cos(theta)) + 0.5 * rho(h) * CdA * v^3
 *
 * Assumptions (shown in the app): 70 kg rider + 8 kg bike, Crr 0.004, CdA 0.32 m2 (seated on the hoods),
 * drivetrain efficiency 97.6 %, still air, air density falling with altitude. Real times also depend on
 * wind, road surface, pacing and fatigue, so this is an estimate, not a prediction.
 */
class RideModel(val climb: Climb, val wattsPerKg: Float) {
    companion object {
        const val RIDER_KG = 70f
        const val BIKE_KG = 8f
        const val CRR = 0.004f
        const val CDA = 0.32f
        const val ETA = 0.976f
        const val G = 9.81f
    }

    val powerW = wattsPerKg * RIDER_KG

    /** Cumulative time (s) at each profile point. */
    val times: FloatArray

    init {
        val p = climb.profile
        times = FloatArray(p.size)
        for (i in 1 until p.size) {
            val dd = (p[i].d - p[i - 1].d).coerceAtLeast(0.01f)
            val grade = (p[i].e - p[i - 1].e) / dd
            val h = (p[i].e + p[i - 1].e) / 2f
            times[i] = times[i - 1] + dd / speed(grade, h)
        }
    }

    val totalTimeS: Float get() = times.last()
    val avgSpeedKmh: Float get() = climb.lengthM / totalTimeS * 3.6f
    /** Vertical ascent rate in metres per hour (VAM). */
    val vam: Float get() = climb.netGainM / (totalTimeS / 3600f)

    private fun speed(grade: Float, elevationM: Float): Float {
        val theta = atan(grade)
        val mass = RIDER_KG + BIKE_KG
        val rho = 1.225f * exp(-elevationM / 8434f)
        val resist = mass * G * (sin(theta) + CRR * cos(theta))
        val target = powerW * ETA
        var lo = 0.3f
        var hi = 30f
        repeat(50) {
            val v = (lo + hi) / 2f
            val need = v * resist + 0.5f * rho * CDA * v * v * v
            if (need > target) hi = v else lo = v
        }
        return (lo + hi) / 2f
    }

    /** Distance (m) reached after [t] seconds. */
    fun distanceAt(t: Float): Float {
        val p = climb.profile
        if (t <= 0f) return 0f
        if (t >= totalTimeS) return climb.lengthM
        var i = times.indexOfFirst { it >= t }
        if (i <= 0) i = 1
        val f = (t - times[i - 1]) / (times[i] - times[i - 1])
        return p[i - 1].d + (p[i].d - p[i - 1].d) * f
    }

    /** Time (s) needed to reach [d] metres. */
    fun timeAt(d: Float): Float {
        val p = climb.profile
        if (d <= 0f) return 0f
        if (d >= climb.lengthM) return totalTimeS
        var i = p.indexOfFirst { it.d >= d }
        if (i <= 0) i = 1
        val f = (d - p[i - 1].d) / (p[i].d - p[i - 1].d)
        return times[i - 1] + (times[i] - times[i - 1]) * f
    }
}

fun formatDuration(seconds: Float): String {
    val s = seconds.toInt().coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

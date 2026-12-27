package io.github.antonmareo10.climbscape.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.Composable
import io.github.antonmareo10.climbscape.data.Climb

/**
 * Elevation profile drawn to a shared scale: x = distance from the bottom of the climb, y = absolute
 * elevation. The main climb is filled by gradient class; an optional comparison climb is drawn as an
 * outline on the same axes so the two can be compared honestly.
 */
@Composable
fun ProfileChart(
    main: Climb,
    compare: Climb?,
    mainDistance: Float,
    compareDistance: Float?,
    xMaxM: Float,
    yMinM: Float,
    yMaxM: Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    ink: Color = Color.White,
    compareInk: Color = Color(0xFF5B8DEF),
) {
    Canvas(
        modifier.pointerInput(main.id, xMaxM) {
            detectTapGestures { pos -> onSeek((pos.x / size.width * xMaxM).coerceIn(0f, main.lengthM)) }
        }
    ) {
        val w = size.width
        val h = size.height
        fun x(d: Float) = d / xMaxM * w
        fun y(e: Float) = h - (e - yMinM) / (yMaxM - yMinM) * h

        // horizontal grid every 200 m of elevation
        var gridE = (Math.ceil(yMinM / 200.0) * 200).toFloat()
        while (gridE < yMaxM) {
            drawLine(ink.copy(alpha = 0.14f), Offset(0f, y(gridE)), Offset(w, y(gridE)), 1.5f)
            gridE += 200f
        }
        // vertical grid every km
        var km = 1000f
        while (km < xMaxM) {
            drawLine(ink.copy(alpha = 0.08f), Offset(x(km), 0f), Offset(x(km), h), 1.5f)
            km += 1000f
        }

        // main climb: one filled quad per profile segment, coloured by its gradient class
        val p = main.profile
        for (i in 0 until p.size - 1) {
            val a = p[i]
            val b = p[i + 1]
            val grade = (b.e - a.e) / (b.d - a.d).coerceAtLeast(1f) * 100f
            val c = main.gradeClasses[main.gradeClassIndex(grade)]
            val reached = b.d <= mainDistance
            val path = Path().apply {
                moveTo(x(a.d), h)
                lineTo(x(a.d), y(a.e))
                lineTo(x(b.d), y(b.e))
                lineTo(x(b.d), h)
                close()
            }
            drawPath(path, Color(c.r, c.g, c.b, if (reached || mainDistance <= 0f) 1f else 0.55f))
        }
        val outline = Path().apply {
            moveTo(x(p.first().d), y(p.first().e))
            p.forEach { lineTo(x(it.d), y(it.e)) }
        }
        drawPath(outline, ink.copy(alpha = 0.85f), style = Stroke(width = 2.5f))

        // comparison climb as a dashed outline on the same axes
        if (compare != null) {
            val cp = compare.profile
            val path = Path().apply {
                moveTo(x(cp.first().d), y(cp.first().e))
                cp.forEach { lineTo(x(it.d), y(it.e)) }
            }
            drawPath(
                path, compareInk,
                style = Stroke(width = 4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)))
            )
            if (compareDistance != null) {
                val s = compare.sampleAt(compareDistance)
                drawCircle(compareInk, 9f, Offset(x(s.d), y(s.e)))
                drawCircle(Color(0xFFFFC21A), 4f, Offset(x(s.d), y(s.e)))
            }
        }

        // rider cursor on the main climb
        val s = main.sampleAt(mainDistance)
        drawLine(ink.copy(alpha = 0.7f), Offset(x(s.d), 0f), Offset(x(s.d), h), 2f)
        drawCircle(ink, 11f, Offset(x(s.d), y(s.e)))
        drawCircle(Color(0xFFFFC21A), 5f, Offset(x(s.d), y(s.e)))
    }
}

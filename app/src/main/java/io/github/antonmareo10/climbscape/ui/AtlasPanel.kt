package io.github.antonmareo10.climbscape.ui

import android.os.Bundle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.SegmentControl
import com.pico.spatial.ui.design.SegmentItem
import com.pico.spatial.ui.design.Slider
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.StageStyle
import io.github.antonmareo10.climbscape.data.Climb
import io.github.antonmareo10.climbscape.data.formatDuration
import io.github.antonmareo10.climbscape.state.ClimbStore
import io.github.antonmareo10.climbscape.state.Slot
import kotlinx.coroutines.launch
import java.util.Locale

/** Default container (manifest): the main 3D relief. */
const val MAIN_RELIEF_ID = "ClimbscapeRelief"
/** Planar atlas window. */
const val ATLAS_ID = "ClimbscapeAtlas"
const val ATLAS_TAG = "atlas"
/** Comparison relief window. */
const val RELIEF_ID = "ReliefVolume"
const val STAGE_ID = "TableStage"
const val SLOT_KEY = "SLOT"

private val PanelBg = Color.Transparent // the window uses the system frosted-glass material
private val Accent = Color(0xFFFFC21A)
private val CompareTint = Color(0xFF5B8DEF)

fun fmt1(v: Float) = String.format(Locale.US, "%.1f", v)
fun fmtInt(v: Float) = String.format(Locale.US, "%,d", Math.round(v))

fun gradeColor(c: Climb, grade: Float): Color = c.gradeClasses[c.gradeClassIndex(grade)].let { Color(it.r, it.g, it.b) }

fun reliefBundle(slot: Slot) = Bundle().apply { putString(SLOT_KEY, slot.tag) }

@Composable
fun AtlasPanel() {
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    val mainId by ClimbStore.mainId.collectAsState()
    val compareId by ClimbStore.compareId.collectAsState()
    val sameScale by ClimbStore.sameScale.collectAsState()
    val wkg by ClimbStore.wattsPerKg.collectAsState()
    val exaggeration by ClimbStore.exaggeration.collectAsState()
    val playing by ClimbStore.playing.collectAsState()
    val main = ClimbStore.climb(mainId)
    val compare = compareId?.let { ClimbStore.climb(it) }
    var choosingCompare by remember { mutableStateOf(false) }
    var stageMessage by remember { mutableStateOf<String?>(null) }

    // Open the 3D relief next to the atlas as soon as the app starts.
    val mainReliefOpen by ClimbStore.mainReliefOpen.collectAsState()

    Row(
        Modifier.fillMaxSize().background(PanelBg).padding(28.dp),
        horizontalArrangement = Arrangement.spacedBy(28.dp)
    ) {
        // ---------------------------------------------------------------- climb list
        Column(Modifier.width(300.dp).fillMaxHeight()) {
            Text("Climbscape", color = PicoTheme.colorScheme.labelPrimary, style = PicoTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold))
            Text(
                "Legendary cycling climbs, to scale, from open data",
                color = PicoTheme.colorScheme.labelSecondary, style = PicoTheme.typography.bodySmall
            )
            Spacer(Modifier.height(20.dp))
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ClimbStore.climbs.forEach { c ->
                    ClimbCard(c, selected = c.id == mainId, comparing = c.id == compareId) {
                        choosingCompare = false
                        ClimbStore.selectMain(c.id)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "Terrain: Copernicus DEM GLO-30 (ESA/EU). Roads: © OpenStreetMap contributors (ODbL).",
                color = PicoTheme.colorScheme.labelTertiary, style = PicoTheme.typography.bodyTiny
            )
        }

        // ---------------------------------------------------------------- detail
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(main.name, color = PicoTheme.colorScheme.labelPrimary, style = PicoTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Bold))
                    Text("${main.region}, ${main.country}", color = PicoTheme.colorScheme.labelSecondary, style = PicoTheme.typography.bodyMedium)
                }
                if (!mainReliefOpen) {
                    Button(onClick = { navigator.openWindowContainer(MAIN_RELIEF_ID, Slot.MAIN.tag, reliefBundle(Slot.MAIN)) }) {
                        Text("Show 3D relief")
                    }
                } else {
                    Button(onClick = { ClimbStore.recenterViews() }) { Text("Reset 3D view") }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat("Length", "${fmt1(main.lengthM / 1000f)} km", Modifier.weight(1f))
                Stat("Climbing", "+${fmtInt(main.netGainM)} m", Modifier.weight(1f))
                Stat("Average", "${fmt1(main.avgGradePct)} %", Modifier.weight(1f))
                Stat("Steepest km", "${fmt1(main.max1kmPct)} %", Modifier.weight(1f), gradeColor(main, main.max1kmPct))
                Stat("Steepest 100 m", "${fmt1(main.max100mPct)} %", Modifier.weight(1f), gradeColor(main, main.max100mPct))
                Stat("Summit", "${fmtInt(main.summitElevM)} m", Modifier.weight(1f))
            }

            ProfileCard(main, compare)

            // ---------------------------------------------------------------- ride simulation
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(PicoTheme.colorScheme.fillSecondary).padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                Column(Modifier.weight(1.3f)) {
                    Text("Your power: ${fmt1(wkg)} W/kg  (${fmtInt(wkg * 70f)} W at 70 kg)", color = PicoTheme.colorScheme.labelPrimary, style = PicoTheme.typography.titleSmall)
                    Slider(
                        value = wkg,
                        onValueChange = { ClimbStore.setWattsPerKg(it) },
                        valueRange = 2f..6.5f,
                        onValueChangeFinished = {},
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "2 W/kg leisure · 3.5 strong amateur · 6+ Grand Tour climber",
                        color = PicoTheme.colorScheme.labelTertiary, style = PicoTheme.typography.bodyTiny
                    )
                }
                RaceSummary(main, compare, wkg, Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { ClimbStore.togglePlay() },
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black)
                    ) { Text(if (playing) "Pause" else "Ride it") }
                    Button(onClick = { ClimbStore.resetRide() }) { Text("Restart") }
                }
            }

            // ---------------------------------------------------------------- view controls
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Vertical scale", color = PicoTheme.colorScheme.labelSecondary, style = PicoTheme.typography.labelMedium)
                val options = listOf(1f, 1.5f, 2f, 3f)
                SegmentControl(modifier = Modifier.width(400.dp).height(48.dp)) {
                    options.forEach { v ->
                        SegmentItem(
                            title = { Text(if (v == 1f) "True 1×" else "${if (v % 1f == 0f) v.toInt().toString() else fmt1(v)}×") },
                            selected = exaggeration == v,
                            onClick = { ClimbStore.setExaggeration(v) }
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (compare == null) {
                    Button(onClick = { choosingCompare = !choosingCompare }) { Text(if (choosingCompare) "Cancel" else "Compare…") }
                }
                Button(onClick = {
                    scope.launch {
                        when (val r = navigator.openStage(STAGE_ID, StageStyle.Mixed)) {
                            is OpenStageResult.Allowed -> stageMessage = null
                            is OpenStageResult.NotAllowed -> stageMessage = "Table mode is not available right now."
                            is OpenStageResult.Error -> stageMessage = "Table mode failed: ${r.reason}"
                        }
                    }
                }) { Text("Table mode") }
            }
            if (compare != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        "Comparing with ${compare.name.substringBefore(" (")}",
                        color = PicoTheme.colorScheme.labelSecondary, style = PicoTheme.typography.labelMedium
                    )
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { ClimbStore.setSameScale(!sameScale) }) {
                        Text(if (sameScale) "Same scale: on" else "Same scale: off")
                    }
                    Button(onClick = {
                        navigator.closeWindowContainer(RELIEF_ID, Slot.COMPARE.tag)
                        ClimbStore.closeCompare()
                    }) { Text("End comparison") }
                }
            }
            val shownEx = shownExaggeration(main, mainId, compareId, sameScale, exaggeration)
            if (shownEx < exaggeration) {
                Text(
                    if (compareId != null && sameScale) "Both reliefs are shown at ${fmt1(shownEx)}× so their heights compare honestly and the summits stay low."
                    else "${main.name} is shown at ${fmt1(shownEx)}× in the window so its summit stays low.",
                    color = PicoTheme.colorScheme.labelSecondary, style = PicoTheme.typography.bodySmall
                )
            }
            stageMessage?.let { Text(it, color = PicoTheme.colorScheme.alert, style = PicoTheme.typography.bodySmall) }
            if (choosingCompare) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Compare with:", color = PicoTheme.colorScheme.labelSecondary, style = PicoTheme.typography.labelMedium)
                    ClimbStore.climbs.filter { it.id != mainId }.forEach { c ->
                        Button(onClick = {
                            choosingCompare = false
                            ClimbStore.openCompare(c.id)
                            navigator.openWindowContainer(RELIEF_ID, Slot.COMPARE.tag, reliefBundle(Slot.COMPARE))
                        }, size = ButtonDefaults.Small) { Text(c.name.substringBefore(" (")) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ClimbCard(c: Climb, selected: Boolean, comparing: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (selected) PicoTheme.colorScheme.fillPrimary else PicoTheme.colorScheme.fillSecondary)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(6.dp, 40.dp).clip(RoundedCornerShape(3.dp)).background(gradeColor(c, c.avgGradePct)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            val ink = if (selected) PicoTheme.colorScheme.labelPrimaryLight else PicoTheme.colorScheme.labelPrimary
            Text(c.name, color = ink, style = PicoTheme.typography.titleSmall)
            Text(
                "${c.region} · ${fmt1(c.lengthM / 1000f)} km · ${fmt1(c.avgGradePct)} % avg",
                color = if (selected) ink.copy(alpha = 0.72f) else PicoTheme.colorScheme.labelSecondary,
                style = PicoTheme.typography.labelSmall
            )
        }
        if (comparing) Text("vs", color = CompareTint, style = PicoTheme.typography.labelMedium)
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier, accent: Color? = null) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(PicoTheme.colorScheme.fillSecondary).padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text(label, color = PicoTheme.colorScheme.labelSecondary, style = PicoTheme.typography.labelSmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (accent != null) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(accent))
                Spacer(Modifier.width(6.dp))
            }
            Text(value, color = PicoTheme.colorScheme.labelPrimary, style = PicoTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
        }
    }
}

@Composable
private fun ProfileCard(main: Climb, compare: Climb?) {
    val t by ClimbStore.simTime.collectAsState()
    val wkg by ClimbStore.wattsPerKg.collectAsState()
    val mainModel = ClimbStore.rideModel(main.id, wkg)
    val mainD = mainModel.distanceAt(t)
    val compareD = compare?.let { ClimbStore.rideModel(it.id, wkg).distanceAt(t) }
    val xMax = maxOf(main.lengthM, compare?.lengthM ?: 0f)
    val lo = minOf(main.profile.minOf { it.e }, compare?.profile?.minOf { it.e } ?: Float.MAX_VALUE)
    val hi = maxOf(main.profile.maxOf { it.e }, compare?.profile?.maxOf { it.e } ?: 0f)
    val yMin = (Math.floor((lo - 50) / 200.0) * 200).toFloat().coerceAtLeast(0f)
    val yMax = (Math.ceil((hi + 80) / 200.0) * 200).toFloat()
    val here = main.sampleAt(mainD)
    val localGrade = main.gradeAhead(mainD)

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(PicoTheme.colorScheme.fillSecondary).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "km ${fmt1(mainD / 1000f)}  ·  ${fmtInt(here.e)} m  ·  ",
                color = PicoTheme.colorScheme.labelPrimary, style = PicoTheme.typography.titleSmall
            )
            Box(Modifier.size(12.dp).clip(RoundedCornerShape(6.dp)).background(gradeColor(main, localGrade)))
            Text(
                " ${fmt1(localGrade)} %   ·   ${formatDuration(minOf(t, mainModel.totalTimeS))}",
                color = PicoTheme.colorScheme.labelPrimary, style = PicoTheme.typography.titleSmall
            )
            Spacer(Modifier.weight(1f))
            Text("Tap the profile or the 3D road to jump", color = PicoTheme.colorScheme.labelTertiary, style = PicoTheme.typography.bodyTiny)
        }
        Row(Modifier.fillMaxWidth().height(230.dp)) {
            Column(Modifier.fillMaxHeight().width(56.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Text("${fmtInt(yMax)} m", color = PicoTheme.colorScheme.labelTertiary, style = PicoTheme.typography.bodyTiny)
                Text("${fmtInt(yMin)} m", color = PicoTheme.colorScheme.labelTertiary, style = PicoTheme.typography.bodyTiny)
            }
            ProfileChart(
                main = main, compare = compare, mainDistance = mainD, compareDistance = compareD,
                xMaxM = xMax, yMinM = yMin, yMaxM = yMax,
                onSeek = { ClimbStore.seekMainTo(it) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
                ink = PicoTheme.colorScheme.labelPrimary,
                compareInk = CompareTint,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Spacer(Modifier.width(56.dp))
            Text("0 km", color = PicoTheme.colorScheme.labelTertiary, style = PicoTheme.typography.bodyTiny)
            main.gradeClasses.forEach { gc ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(Color(gc.r, gc.g, gc.b)))
                    Spacer(Modifier.width(5.dp))
                    Text(gc.label, color = PicoTheme.colorScheme.labelSecondary, style = PicoTheme.typography.labelSmall)
                }
            }
            if (compare != null) {
                Text("- - ${compare.name}", color = CompareTint, style = PicoTheme.typography.labelSmall)
            }
            Spacer(Modifier.weight(1f))
            Text("${fmt1(xMax / 1000f)} km", color = PicoTheme.colorScheme.labelTertiary, style = PicoTheme.typography.bodyTiny)
        }
    }
}

@Composable
private fun RaceSummary(main: Climb, compare: Climb?, wkg: Float, modifier: Modifier = Modifier) {
    val m = ClimbStore.rideModel(main.id, wkg)
    Column(modifier) {
        Text("Estimated time", color = PicoTheme.colorScheme.labelSecondary, style = PicoTheme.typography.labelSmall)
        Text(formatDuration(m.totalTimeS), color = PicoTheme.colorScheme.labelPrimary, style = PicoTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold))
        Text(
            "${fmt1(m.avgSpeedKmh)} km/h · VAM ${fmtInt(m.vam)} m/h",
            color = PicoTheme.colorScheme.labelSecondary, style = PicoTheme.typography.labelSmall
        )
        if (compare != null) {
            val c = ClimbStore.rideModel(compare.id, wkg)
            Text(
                "${compare.name.substringBefore(" (")}: ${formatDuration(c.totalTimeS)}",
                color = CompareTint, style = PicoTheme.typography.labelMedium
            )
        }
    }
}

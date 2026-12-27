package io.github.antonmareo10.climbscape.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.LookAtComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.ViewCoordinateSpace
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.sense.base.AnchorUpdate
import com.pico.spatial.sense.base.SemanticLabelType
import com.pico.spatial.sense.plane.PlaneAnchor
import com.pico.spatial.sense.plane.PlaneOrientation
import com.pico.spatial.sense.plane.PlaneTrackingManager
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import io.github.antonmareo10.climbscape.data.formatDuration
import io.github.antonmareo10.climbscape.state.ClimbStore
import io.github.antonmareo10.climbscape.state.Slot
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.atan2
import kotlin.math.hypot
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "Climbscape"
const val SPATIAL_DATA_PERMISSION = "com.picovr.permission.SPATIAL_DATA"

/** Where the relief goes in Table mode, in Stage space (metres, origin at the user's feet, -Z forward). */
private data class TableSpot(val top: Vector3, val sizeM: Float, val found: Boolean, val what: String)

private val TABLE_HIDES = listOf(MAIN_RELIEF_ID, ATLAS_ID, RELIEF_ID)


/**
 * Table mode: a Full Space stage with passthrough. Plane detection looks for a real horizontal surface (a table
 * first) and the relief is laid on it at a large scale so the user can walk around it while the ride plays.
 */
@Composable
fun TableStage() {
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    val mainId by ClimbStore.mainId.collectAsState()
    val climb = ClimbStore.climb(mainId)
    val ex by ClimbStore.exaggeration.collectAsState()
    val holder = remember(mainId) { SceneHolder().apply { yaw = climb.viewYaw; maxReliefM = 0.45f } }
    var root by remember { mutableStateOf<Entity?>(null) }
    var spot by remember { mutableStateOf<TableSpot?>(null) }
    var status by remember { mutableStateOf("Looking for a table…") }
    var hidden by remember { mutableStateOf(emptyList<String>()) }

    // The system only restores minimized windows while a stage is open, so bring them back first, then close.
    fun leave() = scope.launch {
        hidden.forEach { id ->
            val ok = runCatching { navigator.restoreWindowContainer(id, null) }.getOrDefault(false)
            Log.i(TAG, "restore $id -> $ok")
        }
        hidden = emptyList()
        navigator.closeStage()
    }

    LaunchedEffect(mainId) {
        ClimbStore.rideEvents.collect { e -> if (e.slot == Slot.MAIN) holder.play(e.kind) }
    }

    DisposableEffect(Unit) {
        ClimbStore.tableOpen = true
        RiderSystemRegistry.acquire()
        // only the table-top relief should be visible while the stage is open; the windows come back on exit
        hidden = TABLE_HIDES.filter { id ->
            runCatching { navigator.minimizeWindowContainer(id, null) }
                .onFailure { Log.w(TAG, "minimize $id failed", it) }.getOrDefault(false)
        }
        Log.i(TAG, "minimized windows: $hidden")
        onDispose {
            ClimbStore.tableOpen = false
            RiderSystemRegistry.release()
            runCatching { PlaneTrackingManager.stop() }
            // the stage was closed some other way (not with our button): try to bring the windows back anyway
            hidden.forEach { id ->
                val ok = runCatching { navigator.restoreWindowContainer(id, null) }.getOrDefault(false)
                Log.i(TAG, "restore on dispose $id -> $ok")
            }
        }
    }

    LaunchedEffect(Unit) {
        val granted = ensureSpatialDataPermission(context)
        val found = if (granted) findTable() else null
        val s = found ?: TableSpot(Vector3(0f, 0.72f, -1.0f), 0.85f, false, "")
        status = when {
            !granted -> "Spatial data permission denied, so the relief floats at table height in front of you."
            found == null -> "No table detected, so the relief floats at table height in front of you."
            else -> "Placed on the ${s.what} in your room. Walk around it."
        }
        Log.i(TAG, "table spot: $s granted=$granted")
        // turn the relief so its lowest edge faces the user (who stands at the stage origin)
        holder.yaw = climb.viewYaw + Math.toDegrees(atan2(-s.top.x, -s.top.z).toDouble()).toFloat()
        spot = s
    }

    key(mainId) {
        SpatialView(
            modifier = Modifier.fillMaxSize().pointerInput(mainId) {
                detectSpatialDragGesture(context) { drag ->
                    holder.yaw += drag.dragAmount.x * 0.25f
                    holder.applyYaw()
                    ClimbStore.markGestureUsed()
                }
            }.pointerInput(mainId) {
                detectSpatialTapGesture(context) { tap ->
                    val content = holder.content ?: return@detectSpatialTapGesture
                    val table = holder.table ?: return@detectSpatialTapGesture
                    val inView = content.convertPosition(
                        Vector3(tap.position.x, tap.position.y, tap.position.z),
                        ViewCoordinateSpace.Local, content.localSpatialCoordinateSpace
                    )
                    val local = table.convertPositionFrom(inView, null)
                    val d = climb.nearestDistance(local.x, local.z)
                    Log.i(TAG, "table tap local=$local -> d=$d")
                    ClimbStore.markGestureUsed()
                    ClimbStore.seekMainTo(d)
                }
            },
            attachments = {
                AttachmentPanel(id = "hud") { TableHud(status) { leave() } }
                AttachmentPanel(id = "summit") { SummitLabel(climb) }
            },
            initial = { content, attachments ->
                holder.content = content
                val r = Entity().apply { setName("tableRoot") }
                content.addEntity(r)
                root = r
                val s = spot
                val table = buildRelief(holder, climb, Slot.MAIN, s?.sizeM ?: 0.85f, attachments.entity("summit"))
                table.components[TransformComponent::class.java]?.setScaleVector(Vector3(0f, 0f, 0f)) // hidden until placed
                r.addChild(table)
                attachments.entity("hud")?.let { hud ->
                    hud.components.set(LookAtComponent().apply { setViewerAsTarget(); alignLocalUpToWorldUp = true })
                    hud.components[TransformComponent::class.java]?.setScaleVector(Vector3(1.7f, 1.7f, 1.7f))
                    r.addChild(hud)
                }
            },
            update = { _, attachments ->
                val r = root
                val s = spot
                if (r != null && s != null) {
                    // relief base sits just above the surface (its skirt hangs 3.5 % of its width below the base)
                    val topLocal = r.convertPositionFrom(Vector3(s.top.x, s.top.y + 0.036f * s.sizeM + 0.004f, s.top.z), null)
                    holder.base = topLocal
                    holder.apply(s.sizeM, cappedExaggeration(climb, s.sizeM, ex, holder.maxReliefM), climb)
                    holder.applyYaw()
                    // HUD at the front-right corner of the relief, on the user's side, so it never hides the mountain
                    val dist = maxOf(0.01f, hypot(s.top.x, s.top.z))
                    val fx = s.top.x / dist
                    val fz = s.top.z / dist
                    val side = s.sizeM * 0.5f + 0.42f
                    val front = s.sizeM * 0.3f
                    attachments.entity("hud")?.components?.get(TransformComponent::class.java)?.setPosition(
                        r.convertPositionFrom(
                            Vector3(s.top.x - fz * side - fx * front, s.top.y + 0.2f, s.top.z + fx * side - fz * front), null
                        )
                    )
                }
            }
        )
    }
}

@Composable
private fun TableHud(status: String, onExit: () -> Unit) {
    val mainId by ClimbStore.mainId.collectAsState()
    val climb = ClimbStore.climb(mainId)
    val t by ClimbStore.simTime.collectAsState()
    val wkg by ClimbStore.wattsPerKg.collectAsState()
    val playing by ClimbStore.playing.collectAsState()
    val model = ClimbStore.rideModel(climb.id, wkg)
    val d = model.distanceAt(t)
    val s = climb.sampleAt(d)
    val g = climb.gradeAhead(d)
    val gestureUsed by ClimbStore.gestureUsed.collectAsState()
    Column(
        Modifier.clip(RoundedCornerShape(24.dp)).background(Color(0xE6111821)).padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(climb.name, color = Color.White, style = PicoTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("km ${fmt1(d / 1000f)}  ·  ${fmtInt(s.e)} m  ·", color = Color.White, style = PicoTheme.typography.bodyLarge)
            Box(Modifier.size(12.dp).clip(RoundedCornerShape(6.dp)).background(gradeColor(climb, g)))
            Text(
                "${fmt1(g)} %  ·  ${formatDuration(minOf(t, model.totalTimeS))} at ${fmt1(wkg)} W/kg",
                color = Color.White, style = PicoTheme.typography.bodyLarge
            )
        }
        Text(status, color = Color(0xFFB9C3CE), style = PicoTheme.typography.bodySmall)
        if (!gestureUsed) Text(GESTURE_HINT, color = Color(0xFFFFC21A), style = PicoTheme.typography.bodySmall)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { ClimbStore.togglePlay() },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFC21A), contentColor = Color.Black)
            ) { Text(if (playing) "Pause" else "Ride it") }
            Button(onClick = { ClimbStore.resetRide() }) { Text("Restart") }
            Spacer(Modifier.width(12.dp))
            Button(onClick = onExit) { Text("Leave table mode") }
        }
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Requests the runtime permission needed for plane data and waits (up to ~30 s) for the user's answer. */
private suspend fun ensureSpatialDataPermission(context: Context): Boolean {
    fun granted() = ContextCompat.checkSelfPermission(context, SPATIAL_DATA_PERMISSION) == PackageManager.PERMISSION_GRANTED
    if (granted()) return true
    val activity = context.findActivity() ?: return false
    ActivityCompat.requestPermissions(activity, arrayOf(SPATIAL_DATA_PERMISSION), 7)
    repeat(60) {
        delay(500)
        if (granted()) return true
    }
    return granted()
}

/** Picks the best horizontal surface: a detected TABLE first, otherwise the nearest table-height upward plane. */
private suspend fun findTable(): TableSpot? = coroutineScope {
    // recommended order: collect deltas first, then start the manager, then load the snapshot
    val seen = ConcurrentHashMap<java.util.UUID, PlaneAnchor>()
    val collector = launch {
        PlaneTrackingManager.anchorUpdates().collect { u ->
            if (u.event == AnchorUpdate.Event.REMOVED) seen.remove(u.anchor.anchorUUID) else seen[u.anchor.anchorUUID] = u.anchor
        }
    }
    try {
        runCatching { PlaneTrackingManager.start() }.onFailure { Log.w(TAG, "plane tracking start failed", it); return@coroutineScope null }
        var result: TableSpot? = null
        for (attempt in 0 until 20) {
            runCatching { PlaneTrackingManager.loadAllAnchors() }
                .onSuccess { snap -> snap.forEach { seen[it.anchorUUID] = it } }
                .onFailure { Log.w(TAG, "loadAllAnchors failed", it) }
            val anchors = seen.values.toList()
            if (attempt % 5 == 0 || anchors.isNotEmpty()) {
                Log.i(TAG, "planes(${anchors.size}) state=${PlaneTrackingManager.state}: " + anchors.joinToString { a ->
                    "${a.semantics}/${a.planeOrientation} p=${a.transform.position} bb=${a.boundingBoxSize.x}x${a.boundingBoxSize.y}"
                })
            }
            result = pickTable(anchors)
            if (result != null) break
            delay(400)
        }
        result
    } finally {
        collector.cancel()
    }
}

private val NOT_A_SURFACE = setOf(
    SemanticLabelType.FLOOR, SemanticLabelType.CEILING, SemanticLabelType.WALL, SemanticLabelType.DOOR,
    SemanticLabelType.WINDOW, SemanticLabelType.CURTAIN, SemanticLabelType.WALL_ART, SemanticLabelType.SCREEN,
    SemanticLabelType.VIRTUAL_WALL, SemanticLabelType.HUMAN,
)

/**
 * Chooses where to lay the relief: a real table first, then a bed, then any other horizontal surface at furniture
 * height. Within a class, nearer and larger surfaces win. (Both horizontal orientations are accepted because
 * devices and the emulator differ in which side of a furniture plane they report.)
 */
private fun pickTable(anchors: List<PlaneAnchor>): TableSpot? {
    fun rank(a: PlaneAnchor) = when (a.semantics) {
        SemanticLabelType.TABLE -> 0
        SemanticLabelType.BED -> 1
        else -> 2
    }
    val best = anchors
        .filter { a ->
            val bb = a.boundingBoxSize
            val p = a.transform.position
            (a.planeOrientation == PlaneOrientation.HORIZONTAL_UPWARD || a.planeOrientation == PlaneOrientation.HORIZONTAL_DOWNWARD) &&
                a.semantics !in NOT_A_SURFACE &&
                p.y in 0.35f..1.2f && minOf(bb.x, bb.y) >= 0.35f && hypot(p.x, p.z) <= 4f
        }
        .sortedWith(
            compareBy(
                { rank(it) },
                { hypot(it.transform.position.x, it.transform.position.z) - 0.5f * minOf(it.boundingBoxSize.x, it.boundingBoxSize.y) },
            )
        )
        .firstOrNull() ?: return null
    val bb = best.boundingBoxSize
    val what = when (best.semantics) {
        SemanticLabelType.TABLE -> "table"
        SemanticLabelType.BED -> "bed"
        SemanticLabelType.SOFA -> "sofa"
        SemanticLabelType.CABINET -> "cabinet"
        else -> "surface"
    }
    return TableSpot(best.transform.position, (0.9f * minOf(bb.x, bb.y)).coerceIn(0.6f, 1.1f), true, what)
}

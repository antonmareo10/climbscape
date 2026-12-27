package io.github.antonmareo10.climbscape.ui

import android.os.Bundle
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Component
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.EntityQueryCondition
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.LoadType
import com.pico.spatial.core.ecs.LookAtComponent
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.ObjectAudioComponent
import com.pico.spatial.core.ecs.SceneUpdateContext
import com.pico.spatial.core.ecs.System
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.ViewCoordinateSpace
import com.pico.spatial.core.ecs.audio.AudioPlayerController
import com.pico.spatial.core.ecs.audio.Directivity
import com.pico.spatial.core.ecs.audio.DistanceAttenuationMode
import com.pico.spatial.core.ecs.resource.AudioResource
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.dsl.registerSystem
import com.pico.spatial.ui.foundation.dsl.unregisterSystem
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import io.github.antonmareo10.climbscape.data.Climb
import io.github.antonmareo10.climbscape.data.formatDuration
import io.github.antonmareo10.climbscape.state.ClimbStore
import io.github.antonmareo10.climbscape.state.RideEventKind
import io.github.antonmareo10.climbscape.state.Slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "Climbscape"

/** Secondary text on the dark label chips that float inside the volume. */
private val OnDarkSecondary = Color(0xFFB9C3CE)

/** First-run hint shown until the user taps or drags a relief. */
const val GESTURE_HINT = "Pinch the road to move the rider. Pinch and drag to turn the relief."

/** Width of the terrain square in metres inside the volume (kept inside the bounds at any yaw). */
const val RELIEF_SIZE_M = 0.64f
/** Height of the relief base inside the volume (the volume spans y = -0.36 .. +0.36). */
const val RELIEF_BASE_Y = -0.29f
/** Tallest a relief may stand in a window, so the summit stays below the viewer\'s eye line. */
const val WINDOW_MAX_RELIEF_M = 0.28f
/** In windows the relief is tilted towards the viewer so its surface, not its side, faces the eyes. */
const val WINDOW_TILT_DEG = 18f
/** Height of the tilted relief's centre in the volume (the near edge dips, the far edge rises). */
const val WINDOW_PIVOT_Y = -0.20f
/** A slight three-quarter turn reads as 3D better than a square-on view. */
const val WINDOW_YAW_OFFSET = -20f

/** Marks the rider marker entity of a slot so the RiderSystem can move it every frame. */
class RiderComponent : Component() {
    var slot: Slot = Slot.MAIN
    var climbId: String = ""
    var lift: Float = 0f
    /** Vertical exaggeration actually applied to this rider's relief (may be capped below the user's choice). */
    var ex: Float = 1f
}

/** Moves every rider marker to the distance reached at the current simulated time. */
class RiderSystem : System() {
    override fun update(context: SceneUpdateContext) {
        context.scene.queryEntity(EntityQueryCondition.hasComponent(RiderComponent::class.java)).forEach { e ->
            val rc = e.components[RiderComponent::class.java] ?: return@forEach
            if (ClimbStore.climbIdFor(rc.slot) != rc.climbId) return@forEach
            val s = ClimbStore.climb(rc.climbId).sampleAt(ClimbStore.distanceFor(rc.slot))
            e.components[TransformComponent::class.java]?.setPosition(Vector3(s.x, s.y * rc.ex + rc.lift, s.z))
        }
    }
}

internal object RiderSystemRegistry {
    private var users = 0
    fun acquire() { if (users++ == 0) registerSystem<RiderSystem>() }
    fun release() { if (--users == 0) unregisterSystem<RiderSystem>() }
}

/** Entities of one relief scene; kept outside composition so gestures and updates can reach them. */
internal class SceneHolder {
    var content: com.pico.spatial.core.container.SpatialViewContent? = null
    var table: Entity? = null
    /** Optional parent of [table] that carries the size, position and a fixed tilt towards the viewer. */
    var pivot: Entity? = null
    var tiltDeg = 0f
    var scaled: MutableList<Entity> = mutableListOf()
    var summit: Entity? = null
    var rider: Entity? = null
    /** Spatial sounds: a bell from the summit pole when a rider arrives, a short lift from the rider at the start. */
    var summitAudio: AudioPlayerController? = null
    var startAudio: AudioPlayerController? = null
    var yaw = -20f
    /** Tallest the relief may get in metres; keeps summits low in the windows. */
    var maxReliefM = WINDOW_MAX_RELIEF_M
    var appliedSize = -1f
    var appliedEx = -1f
    var appliedEpoch = -1
    /** Where the base of the relief sits in its parent space (volume centre for windows, table top for the stage). */
    var base = Vector3(0f, RELIEF_BASE_Y, 0f)
    private var appliedBase: Vector3? = null

    fun play(kind: RideEventKind) {
        val c = (if (kind == RideEventKind.SUMMIT) summitAudio else startAudio) ?: return
        runCatching { c.seekTo(0L); c.play() }.onFailure { Log.w(TAG, "sound $kind failed", it) }
    }

    fun applyYaw() {
        table?.components?.get(TransformComponent::class.java)?.setEulerAngles(EulerAngles(0f, yaw, 0f))
    }

    /** Sizes and places the relief; [ex] is the vertical exaggeration to show (already capped). */
    fun apply(size: Float, ex: Float, climb: Climb) {
        val t = table ?: return
        if (size != appliedSize || base != appliedBase) {
            (pivot ?: t).components[TransformComponent::class.java]?.apply {
                setScaleVector(Vector3(size, size, size))
                setPosition(base)
                if (pivot != null) setEulerAngles(EulerAngles(tiltDeg, 0f, 0f))
            }
            appliedSize = size
            appliedBase = base
        }
        if (ex != appliedEx) {
            scaled.forEach { it.components[TransformComponent::class.java]?.setScaleVector(Vector3(1f, ex, 1f)) }
            val top = climb.profile.last()
            summit?.components?.get(TransformComponent::class.java)?.setPosition(Vector3(top.x, top.y * ex, top.z))
            rider?.components?.get(RiderComponent::class.java)?.ex = ex
            appliedEx = ex
        }
    }
}

/**
 * The vertical exaggeration that can actually be shown: the user's choice, unless that would push the summit above
 * [maxM]. True scale (1×) is always allowed.
 */
fun cappedExaggeration(climb: Climb, sizeM: Float, ex: Float, maxM: Float = WINDOW_MAX_RELIEF_M): Float {
    val trueHeight = climb.reliefTop * sizeM
    return if (trueHeight * ex <= maxM) ex else maxOf(1f, maxM / trueHeight)
}

/**
 * Exaggeration to show for [climb]. With "same scale" in compare mode both reliefs use the lower of their capped
 * values, so heights compare as honestly as widths.
 */
fun shownExaggeration(climb: Climb, mainId: String, compareId: String?, sameScale: Boolean, chosenEx: Float,
                      maxM: Float = WINDOW_MAX_RELIEF_M): Float {
    val own = cappedExaggeration(climb, reliefSize(climb, mainId, compareId, sameScale), chosenEx, maxM)
    if (compareId == null || !sameScale) return own
    return listOf(mainId, compareId).minOf { id ->
        val c = ClimbStore.climb(id)
        cappedExaggeration(c, reliefSize(c, mainId, compareId, true), chosenEx, maxM)
    }
}

/** Real-world-proportional size of a relief: with "same scale", the larger-area climb fills the volume. */
fun reliefSize(climb: Climb, mainId: String, compareId: String?, sameScale: Boolean): Float {
    if (compareId == null || !sameScale) return RELIEF_SIZE_M
    val maxScale = maxOf(ClimbStore.climb(mainId).scaleM, ClimbStore.climb(compareId).scaleM)
    return RELIEF_SIZE_M * climb.scaleM / maxScale
}

@Composable
fun ReliefVolume(slot: Slot) {
    val mainId by ClimbStore.mainId.collectAsState()
    val compareId by ClimbStore.compareId.collectAsState()
    val climbId = if (slot == Slot.MAIN) mainId else compareId

    val navigator = LocalSpatialNavigator.current
    DisposableEffect(Unit) {
        RiderSystemRegistry.acquire()
        if (slot == Slot.MAIN) ClimbStore.setMainReliefOpen(true)
        onDispose {
            RiderSystemRegistry.release()
            if (slot == Slot.MAIN) ClimbStore.setMainReliefOpen(false)
            if (slot == Slot.COMPARE) ClimbStore.closeCompare()
        }
    }
    if (slot == Slot.MAIN) {
        // the atlas (climb list, stats and controls) opens beside the relief on launch
        LaunchedEffect(Unit) { navigator.openWindowContainer(ATLAS_ID, ATLAS_TAG, Bundle()) }
    }

    if (climbId == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Pick a climb to compare in the atlas", color = Color.White, style = PicoTheme.typography.titleMedium)
        }
        return
    }
    key(climbId) { ReliefScene(slot, ClimbStore.climb(climbId)) }
}

@Composable
private fun ReliefScene(slot: Slot, climb: Climb) {
    val context = LocalContext.current
    val holder = remember { SceneHolder().apply {
        base = Vector3(0f, WINDOW_PIVOT_Y, 0f); tiltDeg = WINDOW_TILT_DEG; yaw = climb.viewYaw + WINDOW_YAW_OFFSET
    } }
    val exState: State<Float> = ClimbStore.exaggeration.collectAsState()
    val sameScaleState = ClimbStore.sameScale.collectAsState()
    val mainIdState = ClimbStore.mainId.collectAsState()
    val compareIdState = ClimbStore.compareId.collectAsState()
    val epochState = ClimbStore.viewEpoch.collectAsState()

    LaunchedEffect(slot) {
        ClimbStore.rideEvents.collect { e -> if (e.slot == slot && !ClimbStore.tableOpen) holder.play(e.kind) }
    }

    DisposableEffect(Unit) {
        onDispose {
            holder.pivot?.destroy()
            holder.pivot = null
            holder.table = null
        }
    }

    SpatialView(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(climb.id) {
                detectSpatialDragGesture(context) { drag ->
                    holder.yaw += drag.dragAmount.x * 0.25f
                    holder.applyYaw()
                    ClimbStore.markGestureUsed()
                }
            }
            .pointerInput(climb.id) {
                detectSpatialTapGesture(context) { tap ->
                    val content = holder.content ?: return@detectSpatialTapGesture
                    val table = holder.table ?: return@detectSpatialTapGesture
                    val inView = content.convertPosition(
                        Vector3(tap.position.x, tap.position.y, tap.position.z),
                        ViewCoordinateSpace.Local, content.localSpatialCoordinateSpace
                    )
                    val local = table.convertPositionFrom(inView, null)
                    val d = climb.nearestDistance(local.x, local.z)
                    Log.i(TAG, "tap view=$inView local=$local -> d=$d")
                    ClimbStore.markGestureUsed()
                    if (slot == Slot.MAIN) ClimbStore.seekMainTo(d)
                    else ClimbStore.seekTime(ClimbStore.rideModel(climb.id).timeAt(d))
                }
            },
        attachments = {
            AttachmentPanel(id = "info") { InfoPanel(slot, climb) }
            AttachmentPanel(id = "summit") { SummitLabel(climb) }
        },
        initial = { content, attachments ->
            holder.content = content
            val size = reliefSize(climb, mainIdState.value, compareIdState.value, sameScaleState.value)
            val table = buildRelief(holder, climb, slot, size, attachments.entity("summit"))

            val pivot = Entity().apply { setName("pivot") }
            pivot.addChild(table)
            content.addEntity(pivot)
            holder.pivot = pivot
            holder.table = table
            holder.apply(size, shownExaggeration(climb, mainIdState.value, compareIdState.value, sameScaleState.value, exState.value), climb)
            holder.applyYaw()

            attachments.entity("info")?.let { info ->
                info.components[TransformComponent::class.java]?.apply {
                    setPosition(Vector3(0f, RELIEF_BASE_Y - 0.035f, 0.47f))
                    setScaleVector(Vector3(1.6f, 1.6f, 1.6f))
                }
                content.addEntity(info)
            }
        },
        update = { _, _ ->
            val size = reliefSize(climb, mainIdState.value, compareIdState.value, sameScaleState.value)
            holder.apply(size, shownExaggeration(climb, mainIdState.value, compareIdState.value, sameScaleState.value, exState.value), climb)
            if (epochState.value != holder.appliedEpoch) {
                if (holder.appliedEpoch >= 0) {
                    holder.yaw = climb.viewYaw + WINDOW_YAW_OFFSET
                    holder.applyYaw()
                }
                holder.appliedEpoch = epochState.value
            }
        }
    )
}

private fun unlit(c: Color4) = UnlitMaterial.create(BlendingMode.OPAQUE).apply { setBaseColor(c) }

/**
 * Builds the relief of [climb] (terrain + coloured road + rider marker + summit pole) under a new "table" entity
 * and stores the parts in [holder]. Marker sizes are given in metres and divided by [sizeM], the displayed width.
 */
internal suspend fun buildRelief(holder: SceneHolder, climb: Climb, slot: Slot, sizeM: Float, summitLabel: Entity?): Entity {
    val terrain = withContext(Dispatchers.IO) { Entity.load("asset://climbs/${climb.id}/terrain.glb") }
    val route = withContext(Dispatchers.IO) { Entity.load("asset://climbs/${climb.id}/route.glb") }
    val table = Entity().apply { setName("table") }
    terrain.setName("terrain")
    terrain.components.set(
        CollisionComponent(
            collisionShape = listOf(ShapeResource.createStaticMesh(heightfieldMesh(climb))),
            physicsMaterial = PhysicsMaterialResource(),
        )
    )
    terrain.components.set(InteractableComponent())
    table.addChild(terrain)
    table.addChild(route)
    holder.scaled = mutableListOf(terrain, route)

    // rider marker: a bright bead on a thin pin so it reads from any angle
    val beadR = 0.011f / sizeM
    val pinH = 0.045f / sizeM
    val color = if (slot == Slot.MAIN) Color4(1f, 0.76f, 0.1f, 1f) else Color4(0.36f, 0.55f, 0.94f, 1f)
    val rider = Entity().apply {
        setName("rider")
        components.set(RiderComponent().also { it.slot = slot; it.climbId = climb.id; it.lift = beadR })
    }
    rider.addChild(ModelEntity(MeshResource.createSphere(beadR), unlit(color)))
    rider.addChild(ModelEntity(MeshResource.createCylinder(pinH, 0.0014f / sizeM), unlit(color)).apply {
        components[TransformComponent::class.java]?.setPosition(Vector3(0f, pinH / 2f, 0f))
    })
    table.addChild(rider)
    holder.rider = rider
    holder.startAudio = attachSound(rider, "start", 0.55f)

    // summit pole + floating name label that always faces the viewer
    val poleH = 0.05f / sizeM
    val summit = Entity().apply { setName("summit") }
    summit.addChild(ModelEntity(MeshResource.createCylinder(poleH, 0.0012f / sizeM), unlit(Color4(1f, 1f, 1f, 1f))).apply {
        components[TransformComponent::class.java]?.setPosition(Vector3(0f, poleH / 2f, 0f))
    })
    summitLabel?.let { label ->
        label.components[TransformComponent::class.java]?.apply {
            setPosition(Vector3(0f, poleH + 0.02f / sizeM, 0f))
            setScaleVector(Vector3(2.2f / sizeM, 2.2f / sizeM, 2.2f / sizeM))
        }
        label.components.set(LookAtComponent().apply { setViewerAsTarget() })
        summit.addChild(label)
    }
    table.addChild(summit)
    holder.summit = summit
    holder.summitAudio = attachSound(summit, "summit", 0.8f)
    holder.table = table
    return table
}

/** Gives [entity] a positional (object) sound from assets/audio/[name].wav; sound is optional, so failures only log. */
private fun attachSound(entity: Entity, name: String, volume: Float): AudioPlayerController? = runCatching {
    val res = AudioResource.load("climbscape-$name", "asset://audio/$name.wav", LoadType.FROM_ASSETS)
    entity.components.set(
        ObjectAudioComponent(volume, Directivity(0f, 0f), DistanceAttenuationMode.INVERSE_SQUARED, 0.3f)
    )
    entity.prepareAudio(res)
}.onFailure { Log.w(TAG, "sound $name unavailable", it) }.getOrNull()

/** Low-resolution collision mesh from the exported heightfield (model units, unexaggerated). */
internal fun heightfieldMesh(climb: Climb): MeshResource {
    val n = climb.heightfieldN
    val pos = ArrayList<Vector3>(n * n)
    for (i in 0 until n) for (j in 0 until n) {
        val x = -0.5f + j / (n - 1f)
        val z = -0.5f + i / (n - 1f)
        pos.add(Vector3(x, climb.heightfield[i * n + j], z))
    }
    val idx = ArrayList<Int>((n - 1) * (n - 1) * 6)
    for (i in 0 until n - 1) for (j in 0 until n - 1) {
        val a = i * n + j
        val b = a + 1
        val c = a + n
        val d = c + 1
        idx.addAll(listOf(a, c, b, b, c, d))
    }
    return MeshResource.createWithMeshModel(MeshModel(pos, idx), null, "heightfield-${climb.id}")
}

@Composable
internal fun SummitLabel(climb: Climb) {
    Column(
        Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xE6111821)).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(climb.name.substringBefore(" ("), color = Color.White, style = PicoTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
        Text("${fmtInt(climb.summitElevM)} m", color = OnDarkSecondary, style = PicoTheme.typography.labelSmall)
    }
}

@Composable
private fun InfoPanel(slot: Slot, climb: Climb) {
    val t by ClimbStore.simTime.collectAsState()
    val wkg by ClimbStore.wattsPerKg.collectAsState()
    val model = ClimbStore.rideModel(climb.id, wkg)
    val d = model.distanceAt(t)
    val s = climb.sampleAt(d)
    val g = climb.gradeAhead(d)
    val gestureUsed by ClimbStore.gestureUsed.collectAsState()
    val accent = if (slot == Slot.MAIN) Color(0xFFFFC21A) else Color(0xFF5B8DEF)
    val navigator = LocalSpatialNavigator.current
    Row(
        Modifier.clip(RoundedCornerShape(22.dp)).background(Color(0xE6111821)).padding(horizontal = 22.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).clip(RoundedCornerShape(6.dp)).background(accent))
            Spacer(Modifier.width(10.dp))
            Text(climb.name, color = Color.White, style = PicoTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
            Spacer(Modifier.width(14.dp))
            Text(
                "${fmt1(climb.lengthM / 1000f)} km · ${fmt1(climb.avgGradePct)} % · +${fmtInt(climb.netGainM)} m",
                color = OnDarkSecondary, style = PicoTheme.typography.labelMedium
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("km ${fmt1(d / 1000f)}  ·  ${fmtInt(s.e)} m  ·", color = Color.White, style = PicoTheme.typography.bodyMedium)
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(gradeColor(climb, g)))
            Text(
                "${fmt1(g)} %  ·  ${formatDuration(minOf(t, model.totalTimeS))} at ${fmt1(wkg)} W/kg",
                color = Color.White, style = PicoTheme.typography.bodyMedium
            )
        }
        if (!gestureUsed && slot == Slot.MAIN) {
            Text(GESTURE_HINT, color = Color(0xFFFFC21A), style = PicoTheme.typography.labelMedium)
        }
    }
    if (slot == Slot.MAIN) {
        Spacer(Modifier.width(18.dp))
        Button(onClick = { navigator.openWindowContainer(ATLAS_ID, ATLAS_TAG, Bundle()) }, size = ButtonDefaults.Small) {
            Text("Atlas")
        }
    }
    }
}

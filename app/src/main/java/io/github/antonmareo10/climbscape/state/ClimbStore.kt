package io.github.antonmareo10.climbscape.state

import android.content.Context
import io.github.antonmareo10.climbscape.data.Climb
import io.github.antonmareo10.climbscape.data.ClimbRepository
import io.github.antonmareo10.climbscape.data.RideModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Which 3D relief window a value belongs to. */
enum class Slot(val tag: String) { MAIN("main"), COMPARE("compare");

    companion object { fun of(tag: String?) = entries.firstOrNull { it.tag == tag } ?: MAIN }
}

/** Moments of a ride that the 3D scenes mark with a sound. */
enum class RideEventKind { START, SUMMIT }

data class RideEvent(val slot: Slot, val kind: RideEventKind)

/**
 * Process-wide state shared by every container of the app (the atlas panel, the relief volumes and the
 * table Stage all run in the same process). Values are exposed as StateFlows so each window collects
 * only what it draws.
 */
object ClimbStore {
    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ticker: Job? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    val climbs: List<Climb> by lazy { ClimbRepository.all(appContext) }
    fun climb(id: String): Climb = ClimbRepository.get(appContext, id)

    private val _mainId = MutableStateFlow("angliru")
    val mainId: StateFlow<String> = _mainId.asStateFlow()

    /** Climb shown in the comparison volume, or null when no comparison is open. */
    private val _compareId = MutableStateFlow<String?>(null)
    val compareId: StateFlow<String?> = _compareId.asStateFlow()

    private val _wattsPerKg = MutableStateFlow(3.5f)
    val wattsPerKg: StateFlow<Float> = _wattsPerKg.asStateFlow()

    private val _exaggeration = MutableStateFlow(1.5f)
    val exaggeration: StateFlow<Float> = _exaggeration.asStateFlow()

    /** Draw both reliefs with the same metres-per-metre so their size can be compared honestly. */
    private val _sameScale = MutableStateFlow(true)
    val sameScale: StateFlow<Boolean> = _sameScale.asStateFlow()

    /** Simulated seconds since both riders left the bottom of their climb. */
    private val _simTime = MutableStateFlow(0f)
    val simTime: StateFlow<Float> = _simTime.asStateFlow()

    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    /** Simulated seconds per real second while playing (60 = a one-hour climb in one minute). */
    var playbackRate = 60f

    /** Monotonic counter that the 3D views watch to know when the user re-centred or reset. */
    private val _viewEpoch = MutableStateFlow(0)
    val viewEpoch: StateFlow<Int> = _viewEpoch.asStateFlow()

    /** Whether the main relief window is currently open (the atlas offers to reopen it when closed). */
    private val _mainReliefOpen = MutableStateFlow(false)
    val mainReliefOpen: StateFlow<Boolean> = _mainReliefOpen.asStateFlow()
    fun setMainReliefOpen(open: Boolean) { _mainReliefOpen.value = open }

    /** Ride starts and summit arrivals, for the spatial sounds of each relief. */
    private val _rideEvents = MutableSharedFlow<RideEvent>(extraBufferCapacity = 8)
    val rideEvents: SharedFlow<RideEvent> = _rideEvents.asSharedFlow()

    /** Becomes true once the user has tapped or dragged a relief; until then the panels show a short hint. */
    private val _gestureUsed = MutableStateFlow(false)
    val gestureUsed: StateFlow<Boolean> = _gestureUsed.asStateFlow()
    fun markGestureUsed() { _gestureUsed.value = true }

    /** True while the table Stage is open; the minimised windows then stay silent so sounds are not doubled. */
    @Volatile var tableOpen = false

    private val models = HashMap<Pair<String, Float>, RideModel>()

    private fun openSlots(): List<Slot> = if (_compareId.value == null) listOf(Slot.MAIN) else listOf(Slot.MAIN, Slot.COMPARE)

    fun rideModel(climbId: String, wkg: Float = _wattsPerKg.value): RideModel =
        models.getOrPut(climbId to wkg) { RideModel(climb(climbId), wkg) }

    fun climbIdFor(slot: Slot): String? = if (slot == Slot.MAIN) _mainId.value else _compareId.value

    /** Distance reached by the rider of [slot] at the current simulated time. */
    fun distanceFor(slot: Slot): Float {
        val id = climbIdFor(slot) ?: return 0f
        return rideModel(id).distanceAt(_simTime.value)
    }

    /** Longest finishing time among the open climbs: playback stops there. */
    private fun raceEnd(): Float {
        val ids = listOfNotNull(_mainId.value, _compareId.value)
        return ids.maxOf { rideModel(it).totalTimeS }
    }

    fun selectMain(id: String) {
        if (id == _mainId.value) return
        _mainId.value = id
        if (_compareId.value == id) _compareId.value = null
        resetRide()
    }

    fun openCompare(id: String) {
        _compareId.value = id
        resetRide()
    }

    fun closeCompare() {
        _compareId.value = null
    }

    fun setWattsPerKg(v: Float) {
        // keep the same relative position on the climb when the power changes
        val id = _mainId.value
        val before = rideModel(id).distanceAt(_simTime.value)
        _wattsPerKg.value = (Math.round(v * 10f) / 10f).coerceIn(1.5f, 7f)
        _simTime.value = rideModel(id).timeAt(before)
    }

    fun setExaggeration(v: Float) {
        _exaggeration.value = v.coerceIn(1f, 3f)
    }

    fun setSameScale(v: Boolean) {
        _sameScale.value = v
    }

    /** Jump the main rider to a distance (tap on the profile or on the 3D road). */
    fun seekMainTo(distanceM: Float) {
        pause()
        _simTime.value = rideModel(_mainId.value).timeAt(distanceM)
    }

    fun seekTime(t: Float) {
        _simTime.value = t.coerceIn(0f, raceEnd())
    }

    fun togglePlay() = if (_playing.value) pause() else play()

    fun play() {
        if (_simTime.value >= raceEnd() - 0.5f) _simTime.value = 0f
        if (_simTime.value < 1f) openSlots().forEach { _rideEvents.tryEmit(RideEvent(it, RideEventKind.START)) }
        _playing.value = true
        ticker?.cancel()
        ticker = scope.launch {
            var last = System.nanoTime()
            while (isActive && _playing.value) {
                delay(33)
                val now = System.nanoTime()
                val dt = (now - last) / 1e9f
                last = now
                val end = raceEnd()
                val before = _simTime.value
                val t = (before + dt * playbackRate).coerceAtMost(end)
                _simTime.value = t
                openSlots().forEach { slot ->
                    val id = climbIdFor(slot) ?: return@forEach
                    val finish = rideModel(id).totalTimeS
                    if (before < finish && t >= finish) _rideEvents.tryEmit(RideEvent(slot, RideEventKind.SUMMIT))
                }
                if (t >= end) _playing.value = false
            }
        }
    }

    fun pause() {
        _playing.value = false
        ticker?.cancel()
        ticker = null
    }

    fun resetRide() {
        pause()
        _simTime.value = 0f
    }

    fun recenterViews() {
        _viewEpoch.value = _viewEpoch.value + 1
    }
}

package io.github.antonmareo10.climbscape

import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.Placement
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.Stage
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.platform.LengthUnit
import io.github.antonmareo10.climbscape.state.Slot
import io.github.antonmareo10.climbscape.ui.ATLAS_ID
import io.github.antonmareo10.climbscape.ui.AtlasPanel
import io.github.antonmareo10.climbscape.ui.MAIN_RELIEF_ID
import io.github.antonmareo10.climbscape.ui.RELIEF_ID
import io.github.antonmareo10.climbscape.ui.ReliefVolume
import io.github.antonmareo10.climbscape.ui.STAGE_ID
import io.github.antonmareo10.climbscape.ui.TableStage

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        // The 3D relief of the selected climb opens first, in front of the user (properties in AndroidManifest.xml).
        DefaultWindowContainer {
            PicoTheme { ReliefVolume(Slot.MAIN) }
        }

        // Planar atlas: climb list, stats, profile and ride controls. Opens to the left of the relief.
        WindowContainer(
            id = ATLAS_ID,
            form = Form.Planar,
            defaultSize = WindowContainerSize(1240.dp, 900.dp),
            placement = {
                containers.firstOrNull { it.id == MAIN_RELIEF_ID }?.let { Placement.left(it) } ?: Placement.none()
            },
        ) {
            PicoTheme { AtlasPanel() }
        }

        // Second relief for a side-by-side comparison, opened to the right of the main relief.
        WindowContainer(
            id = RELIEF_ID,
            form = Form.Volumetric,
            defaultSize = WindowContainerSize(width = 1.0f, height = 0.72f, depth = 1.0f, unit = LengthUnit.Meters),
            enableMaterialBackground = false,
            placement = {
                containers.firstOrNull { it.id == MAIN_RELIEF_ID }?.let { Placement.right(it) } ?: Placement.none()
            },
        ) {
            PicoTheme { ReliefVolume(Slot.COMPARE) }
        }

        // Table mode: Full Space with passthrough; the relief is laid on a real table found by plane detection.
        Stage(id = STAGE_ID) {
            PicoTheme { TableStage() }
        }
    }

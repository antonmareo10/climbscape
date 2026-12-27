package io.github.antonmareo10.climbscape.content

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.SpatialView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun HomeVolume() {
    SpatialView(
        modifier = Modifier.fillMaxSize(),
        initial = { content, _ ->
            val terrain = withContext(Dispatchers.IO) { Entity.load("asset://climbs/angliru/terrain.glb") }
            val route = withContext(Dispatchers.IO) { Entity.load("asset://climbs/angliru/route.glb") }
            val table = Entity()
            table.components[TransformComponent::class.java]?.apply {
                setPosition(Vector3(0f, -0.2f, 0f))
                scaleBy(0.6f)
            }
            table.addChild(terrain)
            table.addChild(route)
            content.addEntity(table)
        }
    )
}

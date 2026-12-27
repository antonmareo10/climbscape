package io.github.antonmareo10.climbscape.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import io.github.antonmareo10.climbscape.mainApp
import io.github.antonmareo10.climbscape.state.ClimbStore

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ClimbStore.init(this)
        launch(::mainApp)
    }
}

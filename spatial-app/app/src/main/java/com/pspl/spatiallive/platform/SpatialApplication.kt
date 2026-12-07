package com.pspl.spatiallive.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import com.pspl.spatiallive.content.BilibiliChat
import com.pspl.spatiallive.mainApp

class SpatialApplication : Application() {
    internal val bilibiliChat by lazy { BilibiliChat(this) }

    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}

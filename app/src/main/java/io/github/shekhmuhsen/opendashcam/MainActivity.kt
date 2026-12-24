package io.github.shekhmuhsen.opendashcam

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import dagger.hilt.android.AndroidEntryPoint
import io.github.shekhmuhsen.opendashcam.auto.StartNotice
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.service.TripBus
import io.github.shekhmuhsen.opendashcam.ui.AppUi
import io.github.shekhmuhsen.opendashcam.ui.MainViewModel
import io.github.shekhmuhsen.opendashcam.ui.Page

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()
    private val small = mutableStateOf(false)
    private val startNow = mutableStateOf(false)
    private val open = mutableStateOf<Page?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) read(intent)
        setContent { AppUi(model, small.value, startNow.value, open.value) { startNow.value = false; open.value = null } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    private fun read(intent: Intent) {
        if (intent.getBooleanExtra(StartNotice.EXTRA_START, false)) startNow.value = true
        if (intent.getBooleanExtra(EXTRA_HISTORY, false)) open.value = Page.TRIPS
        if (intent.getBooleanExtra(EXTRA_UPDATE, false)) open.value = Page.UPDATE
    }

    override fun onStart() { super.onStart(); TripBus.screenVisible.value = true }

    override fun onStop() {
        if (!isChangingConfigurations) TripBus.screenVisible.value = false
        super.onStop()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val ui = TripBus.ui.value
        // Google Maps needs the only picture-in-picture place, so ours is never used in that mode.
        if (ui.active && !ui.google && model.settings[K.windowMode] == "PIP") {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(ui.width, ui.height)).build())
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        small.value = isInPictureInPictureMode
    }

    companion object { const val EXTRA_HISTORY = "history"; const val EXTRA_UPDATE = "update" }
}

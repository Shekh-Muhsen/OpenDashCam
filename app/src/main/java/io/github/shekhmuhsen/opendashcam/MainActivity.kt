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

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()
    private val small = mutableStateOf(false)
    private val startNow = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) startNow.value = intent.getBooleanExtra(StartNotice.EXTRA_START, false)
        setContent { AppUi(model, small.value, startNow.value) { startNow.value = false } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(StartNotice.EXTRA_START, false)) startNow.value = true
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
}

package io.github.shekhmuhsen.opendashcam.ui

import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import io.github.shekhmuhsen.opendashcam.tr

/** Black page while recording continues. Any touch returns to the app. */
class BlackScreen : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0f }
        WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        setContentView(View(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            contentDescription = tr("Touch to return", "ফিরতে স্পর্শ করুন")
            setOnClickListener { finish() }
        })
    }

    override fun onStart() { super.onStart(); io.github.shekhmuhsen.opendashcam.service.TripBus.screenVisible.value = true }
}

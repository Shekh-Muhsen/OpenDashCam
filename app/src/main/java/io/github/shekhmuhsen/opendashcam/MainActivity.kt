package io.github.shekhmuhsen.opendashcam

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val Amber = Color(0xFFFFC233)
private val Rec = Color(0xFFE5484D)
private val Ink = Color(0xFF101418)
private val Colors = darkColorScheme(primary = Amber, onPrimary = Ink, background = Ink, surface = Ink)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MaterialTheme(colorScheme = Colors) { Surface(Modifier.fillMaxSize()) { LabApp() } } }
    }

    override fun onStart() {
        super.onStart()
        LabState.activityVisible.value = true
    }

    override fun onStop() {
        // Rotation also stops the activity; the floating window must not flash up then.
        if (!isChangingConfigurations) LabState.activityVisible.value = false
        super.onStop()
    }
}

private fun granted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

@Composable
private fun LabApp() {
    val context = LocalContext.current
    val ui by LabState.ui.collectAsStateWithLifecycle()
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val hasCamera = remember(refresh) { granted(context, Manifest.permission.CAMERA) }
    val hasOverlay = remember(refresh) { Settings.canDrawOverlays(context) }
    val mapsVersion = remember(refresh) { GoogleMaps.version(context) }

    var destination by rememberSaveable { mutableStateOf("Hazrat Shahjalal International Airport, Dhaka") }
    var requested by rememberSaveable { mutableStateOf(Layout.CAMERA_FULL) }
    var openMapsWhenReady by rememberSaveable { mutableStateOf(false) }
    var denied by rememberSaveable { mutableStateOf(false) }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        denied = result.resultCode != android.app.Activity.RESULT_OK || data == null
        if (!denied && data != null) {
            openMapsWhenReady = requested != Layout.ANY_APP
            ContextCompat.startForegroundService(context, LabService.startIntent(context, data, requested))
        }
    }

    // Maps opens only after the service holds the camera, while this screen is still visible.
    LaunchedEffect(ui.phase, openMapsWhenReady) {
        if (openMapsWhenReady && ui.phase == Phase.RECORDING) {
            openMapsWhenReady = false
            GoogleMaps.navigate(context, destination)
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (hasCamera) CameraPreview(bindToActivity = !ui.active)
        if (ui.active || ui.phase == Phase.SAVING) {
            RecordingScreen(ui)
        } else {
            SetupScreen(
                ui, hasCamera, hasOverlay, mapsVersion, denied, destination,
                onDestination = { destination = it },
                onAskPermissions = {
                    permissions.launch(
                        buildList {
                            add(Manifest.permission.CAMERA)
                            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                            if (Build.VERSION.SDK_INT <= 28) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        }.toTypedArray(),
                    )
                },
                onStart = { layout ->
                    requested = layout
                    val manager = context.getSystemService(MediaProjectionManager::class.java)
                    consent.launch(
                        if (Build.VERSION.SDK_INT >= 34) {
                            // Hides the "single app" choice, which would record without the camera or without Maps.
                            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                        } else {
                            manager.createScreenCaptureIntent()
                        },
                    )
                },
            )
        }
    }
}

@Composable
private fun CameraPreview(bindToActivity: Boolean) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val description = stringResource(R.string.camera_preview)
    val view = remember { PreviewView(context).apply { contentDescription = description } }
    LaunchedEffect(bindToActivity) { if (bindToActivity) CameraHub.bind(context, owner) }
    LifecycleStartEffect(view) {
        CameraHub.show(view.surfaceProvider)
        onStopOrDispose { }
    }
    AndroidView({ view }, Modifier.fillMaxSize())
}

@Composable
private fun RecordingScreen(ui: LabUi) {
    val context = LocalContext.current
    val paused = ui.phase == Phase.PAUSED
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
        Text(
            when (ui.phase) {
                Phase.SAVING -> stringResource(R.string.saving)
                Phase.PAUSED -> stringResource(R.string.paused, formatTime(ui.elapsedMs))
                else -> stringResource(R.string.rec, formatTime(ui.elapsedMs))
            },
            color = if (paused) Ink else Color.White,
            fontSize = 28.sp,
            modifier = Modifier.background(if (paused) Amber else Ink.copy(alpha = .7f)).padding(12.dp, 6.dp),
        )
        if (ui.active) {
            Column(Modifier.align(Alignment.BottomCenter), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (ui.layout == Layout.CAMERA_FULL) {
                    Text(
                        stringResource(R.string.guide_a),
                        Modifier.background(Ink.copy(alpha = .7f)).padding(12.dp),
                        color = Color.White,
                    )
                    OutlinedButton({ GoogleMaps.openPipSettings(context) }) { Text(stringResource(R.string.pip_missing)) }
                }
                if (ui.layout != Layout.ANY_APP) {
                    OutlinedButton({ GoogleMaps.reopen(context) }) { Text(stringResource(R.string.open_maps)) }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    BigButton(if (paused) R.string.resume else R.string.pause, Amber, Ink) {
                        context.startService(LabService.toggleIntent(context))
                    }
                    BigButton(R.string.stop, Rec, Color.White) { context.startService(LabService.stopIntent(context)) }
                }
            }
        }
    }
}

@Composable
private fun BigButton(label: Int, container: Color, content: Color, onClick: () -> Unit) = Button(
    onClick,
    Modifier.heightIn(min = 80.dp).widthIn(min = 136.dp),
    colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content),
) { Text(stringResource(label), fontSize = 20.sp) }

@Composable
private fun SetupScreen(
    ui: LabUi,
    hasCamera: Boolean,
    hasOverlay: Boolean,
    mapsVersion: String?,
    denied: Boolean,
    destination: String,
    onDestination: (String) -> Unit,
    onAskPermissions: () -> Unit,
    onStart: (Layout) -> Unit,
) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().background(Ink.copy(alpha = .8f)).verticalScroll(rememberScrollState())
            .safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.parked), color = Amber, style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.intro))
        if (!hasCamera) Section(R.string.need_camera) {
            Button(onAskPermissions) { Text(stringResource(R.string.allow)) }
            // Android stops showing the dialog after two refusals; settings is then the only way.
            OutlinedButton({ openAppPage(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }) {
                Text(stringResource(R.string.open_settings))
            }
        }
        if (!hasOverlay) Section(R.string.need_overlay) {
            Button({ openAppPage(context, Settings.ACTION_MANAGE_OVERLAY_PERMISSION) }) {
                Text(stringResource(R.string.open_settings))
            }
        }
        if (denied) Text(stringResource(R.string.consent_denied), color = Amber)
        if (hasCamera) {
            Text(stringResource(R.string.privacy_warning))
            if (mapsVersion != null) {
                OutlinedTextField(
                    destination, onDestination, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.destination)) }, singleLine = true,
                )
                TestButton(R.string.layout_a, destination.isNotBlank()) { onStart(Layout.CAMERA_FULL) }
                TestButton(R.string.layout_b, destination.isNotBlank() && hasOverlay) { onStart(Layout.MAPS_FULL) }
            } else {
                Text(stringResource(R.string.maps_missing))
            }
            TestButton(R.string.layout_c, hasOverlay) { onStart(Layout.ANY_APP) }
        }
        val report = remember(ui.report, mapsVersion, hasOverlay) {
            (listOf(
                "OpenDashCam ${context.packageManager.getPackageInfo(context.packageName, 0).versionName}",
                LabState.deviceLine(),
                "Google Maps: ${mapsVersion ?: "not installed"}",
                "Overlay allowed: $hasOverlay",
            ) + ui.report).joinToString("\n")
        }
        Section(R.string.report) {
            Text(report, style = MaterialTheme.typography.bodySmall)
            OutlinedButton({
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                context.startActivity(Intent.createChooser(send, null))
            }) { Text(stringResource(R.string.share_report)) }
        }
    }
}

@Composable
private fun TestButton(label: Int, enabled: Boolean, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 64.dp), enabled) { Text(stringResource(label), fontSize = 17.sp) }

@Composable
private fun Section(title: Int, content: @Composable ColumnScope.() -> Unit) = Card(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        content()
    }
}

private fun openAppPage(context: Context, action: String) {
    try {
        context.startActivity(Intent(action, "package:${context.packageName}".toUri()))
    } catch (e: android.content.ActivityNotFoundException) {
        LabState.log("Settings page missing: $action", e)
    }
}

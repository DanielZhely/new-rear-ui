package com.newrearui.launcher.ui

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.newrearui.launcher.face.FaceHint
import com.newrearui.launcher.face.FaceScan
import com.newrearui.launcher.face.FaceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

class FaceSetupActivity : ComponentActivity() {
    private val store by lazy { FaceStore(this) }
    private var enrolled by mutableStateOf(false)
    private var preview by mutableStateOf<PreviewView?>(null)
    private var status by mutableStateOf("")
    private var saving by mutableStateOf(false)
    private var denied by mutableStateOf(false)
    private var cameraAllowed by mutableStateOf(false)
    private var scan: FaceScan? = null
    private var prompt: CancellationSignal? = null
    private var authorizedUntil = 0L

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        cameraAllowed = granted
        when {
            !granted -> status = "Allow camera access to use face unlock."
            enrolled -> {
                status = ""
                syncFace()
            }
            else -> confirm(remove = false)
        }
    }

    private fun syncFace() = com.newrearui.launcher.service.Graph.of(applicationContext).bridge.syncRearFace()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enrolled = store.enrolled()
        setContent {
            MiuixTheme(colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme(), smoothRounding = true) {
                Setup()
            }
        }
    }

    private fun begin() {
        if (denied && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + packageName)))
        } else if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.CAMERA)
        } else confirm(remove = false)
    }

    // Always a fresh owner confirmation for enrollment, even if another setting was just unlocked.
    private fun confirm(remove: Boolean) {
        if (prompt != null || saving || scan != null) return
        if (!getSystemService(KeyguardManager::class.java).isDeviceSecure) {
            if (remove) save(null) else status = "Set a phone screen lock first."
            return
        }
        val signal = CancellationSignal()
        prompt = signal
        runCatching {
            BiometricPrompt.Builder(this)
                .setTitle(if (remove) "Delete the saved face?" else "Set up rear face unlock")
                .setSubtitle("Confirm your identity to change rear screen security")
                .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
                .build().authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        if (prompt !== signal || isFinishing || isDestroyed) return
                        prompt = null
                        if (remove) save(null) else {
                            authorizedUntil = SystemClock.elapsedRealtime() + 5_000
                            startIfReady()
                        }
                    }

                    override fun onAuthenticationError(code: Int, message: CharSequence?) {
                        if (prompt !== signal) return
                        prompt = null
                        status = message?.toString().orEmpty()
                    }
                })
        }.onFailure {
            prompt = null
            status = "Couldn’t open phone security. Try again."
        }
    }

    override fun onResume() {
        super.onResume()
        val allowed = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (allowed != cameraAllowed) {
            cameraAllowed = allowed
            if (allowed) denied = false
            status = ""
            syncFace()
        }
        if (!saving) enrolled = store.enrolled()
        // Android dispatches ON_RESUME after onResume. A credential activity can return
        // its success before that event, so resume the pending setup on the next loop.
        window.decorView.post { startIfReady() }
    }

    private fun startIfReady() {
        if (authorizedUntil == 0L || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val valid = SystemClock.elapsedRealtime() < authorizedUntil
        authorizedUntil = 0L
        if (!valid || getSystemService(KeyguardManager::class.java).isDeviceLocked) return
        val view = PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        preview = view
        status = FaceHint.LOOK.prompt
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val camera = FaceScan(this, view, onHint = { status = it.prompt }, onResult = { result ->
            stopScan()
            when (result) {
                is FaceScan.Result.Captured -> save(result.vector)
                is FaceScan.Result.Failure -> status = when (result.reason) {
                    FaceHint.UNAVAILABLE -> "Camera unavailable. Check camera access and close other camera apps."
                    FaceHint.TIMEOUT -> "Scan timed out. Try again in good light."
                    else -> result.reason.prompt + ". Please try again."
                }
                else -> status = "Please try again."
            }
        })
        scan = camera
        camera.start()
    }

    private fun stopScan() {
        scan?.stop()
        scan = null
        preview = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun save(vector: FloatArray?) {
        saving = true
        status = if (vector == null) "Removing face…" else "Saving face…"
        lifecycleScope.launch {
            val ok = try {
                withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                    // A Back gesture can destroy this activity during the file write.
                    // Publish the resulting enrollment even if there is no UI to update.
                    runCatching { if (vector == null) store.remove() else store.save(vector) }
                        .also { syncFace() }.isSuccess
                }
            } finally {
                vector?.fill(0f)
            }
            enrolled = store.enrolled()
            saving = false
            status = when {
                !ok -> "Couldn’t update your saved face. Try again."
                vector == null -> "Face deleted"
                else -> "Face saved"
            }
        }
    }

    override fun onPause() {
        if (scan != null) {
            stopScan()
            status = "Setup paused. Start again when you’re ready."
        }
        super.onPause()
    }

    override fun onDestroy() {
        prompt?.cancel()
        prompt = null
        stopScan()
        super.onDestroy()
    }

    @Composable
    private fun Setup() {
        val colors = MiuixTheme.colorScheme
        val camera = preview
        val primary = colors.primary
        Column(
            Modifier.fillMaxSize().background(colors.surface).systemBarsPadding()
                .verticalScroll(rememberScrollState()).padding(26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("Rear face unlock", fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            Spacer(Modifier.height(24.dp))
            Box(
                Modifier.size(if (camera == null) 118.dp else 248.dp).clip(CircleShape)
                    .background(primary.copy(alpha = 0.09f)).border(2.dp, primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (camera != null) {
                    AndroidView(factory = { camera }, modifier = Modifier.fillMaxSize())
                } else Canvas(Modifier.size(64.dp)) {
                    val w = size.width
                    for (x in listOf(0.31f, 0.69f)) {
                        drawLine(primary, Offset(w*x, w*0.28f), Offset(w*x, w*0.42f), w*0.075f, StrokeCap.Round)
                    }
                    drawArc(primary, 28f, 124f, false, Offset(w*0.2f, w*0.31f), Size(w*0.6f, w*0.5f),
                        style = Stroke(width = w*0.068f, cap = StrokeCap.Round))
                }
            }
            Spacer(Modifier.height(22.dp))
            Text(status.ifBlank {
                when {
                    !enrolled -> "Set up your face"
                    !cameraAllowed -> "Face unlock is paused"
                    else -> "Face unlock is on"
                }
            },
                fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text(
                when {
                    camera != null -> "Keep your face inside the circle in good light. Look straight ahead and hold still."
                    enrolled && !cameraAllowed -> "Allow camera access to use the face already saved on this phone."
                    enrolled -> "Look at the rear camera when the scanner appears. Tap the keypad icon to use your phone’s code at any time."
                    else -> "Set up with the front camera. The rear screen will scan your face automatically when it needs to unlock."
                },
                fontSize = 16.sp, lineHeight = 23.sp, color = colors.onSurface, textAlign = TextAlign.Center,
            )
            if (camera == null) {
                Spacer(Modifier.height(16.dp))
                Text("Only the rear interface opens. Your phone stays locked. A photo, video or similar face could fool this 2D check.",
                    fontSize = 14.sp, lineHeight = 20.sp, color = colors.onSurfaceVariantSummary, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Text("An encrypted face template stays on this phone. No photos or videos are saved. Google ML Kit may send usage and device diagnostics.",
                    fontSize = 14.sp, lineHeight = 20.sp, color = colors.onSurfaceVariantSummary, textAlign = TextAlign.Center)
                Spacer(Modifier.height(24.dp))
                MiuixButton(
                    text = when {
                        denied && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) -> "Open app permissions"
                        enrolled && !cameraAllowed -> "Allow camera access"
                        enrolled -> "Replace saved face"
                        else -> "Set up face unlock"
                    },
                    onClick = ::begin, enabled = !saving, primary = true, modifier = Modifier.fillMaxWidth(),
                )
                if (enrolled) {
                    Spacer(Modifier.height(10.dp))
                    MiuixButton("Turn off and delete face", { confirm(remove = true) },
                        enabled = !saving, danger = true, modifier = Modifier.fillMaxWidth())
                }
            }
            Spacer(Modifier.height(10.dp))
            MiuixButton(if (camera == null) "Done" else "Cancel", { finish() },
                enabled = !saving, modifier = Modifier.fillMaxWidth())
        }
    }
}

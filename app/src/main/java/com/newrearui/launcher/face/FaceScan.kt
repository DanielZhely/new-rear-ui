package com.newrearui.launcher.face

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKit
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One short camera lease. Setup gets a front preview. Verification only uses the rear lens. */
internal class FaceScan(
    context: Context,
    private val preview: PreviewView?,
    private val onHint: (FaceHint) -> Unit,
    private val onResult: (Result) -> Unit,
) : LifecycleOwner {
    sealed interface Result {
        data class Failure(val reason: FaceHint) : Result
        data class Captured(val vector: FloatArray) : Result
        data object Matched : Result
    }

    private val app = context.applicationContext
    private val store = FaceStore(app)
    private val main = Handler(Looper.getMainLooper())
    override val lifecycle = LifecycleRegistry(this)
    private var provider: ProcessCameraProvider? = null
    private val cases = mutableListOf<UseCase>()
    @Volatile private var stopped = false
    private var deadline = 0L
    private val timeout = Runnable { finish(Result.Failure(FaceHint.TIMEOUT)) }

    // Accessed on the serial analysis worker only.
    private var engine: FaceEngine? = null
    private var detector: FaceDetector? = null
    private val inFlight = java.util.Collections.synchronizedList(mutableListOf<com.google.android.gms.tasks.Task<*>>())
    private var enrollment: FaceStore.Enrollment? = null
    private var challenge: FaceChallenge? = null
    private var previousHint: FaceHint? = null
    private var resultSent = false

    fun start() {
        lifecycle.currentState = Lifecycle.State.CREATED
        if (app.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            finish(Result.Failure(FaceHint.UNAVAILABLE))
            return
        }
        val duration = if (preview == null) 4_000L else 25_000L
        deadline = SystemClock.elapsedRealtime() + duration
        main.postDelayed(timeout, duration)
        // Prepare the detector and recognizer in parallel with starting the selected lens.
        worker.execute {
            if (stopped) return@execute
            try {
                if (preview == null) enrollment = store.read()
                challenge = FaceChallenge(enrollment?.vector)
                if (!initialized) {
                    MlKit.initialize(app)
                    initialized = true
                }
                detector = FaceDetection.getClient(FaceDetectorOptions.Builder()
                    .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                    .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                    .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                    .enableTracking().build())
                if (!stopped) engine = FaceEngine(app)
            } catch (e: Throwable) {
                failed(e, FaceHint.ERROR)
            }
        }
        try {
            val future = ProcessCameraProvider.getInstance(app)
            future.addListener({
                if (stopped) return@addListener
                try {
                    val cameras = future.get()
                    provider = cameras
                    val selector = if (preview == null) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                    val analysis = ImageAnalysis.Builder()
                        .setTargetRotation(Surface.ROTATION_0)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(worker, ::analyze)
                    cases.add(analysis)
                    if (preview != null) {
                        cases.add(Preview.Builder().build().apply { setSurfaceProvider(preview.surfaceProvider) })
                    }
                    val camera = cameras.bindToLifecycle(this, selector, *cases.toTypedArray())
                    camera.cameraInfo.cameraState.observe(this) { state ->
                        if (!stopped && state.error != null) finish(Result.Failure(FaceHint.UNAVAILABLE))
                    }
                    lifecycle.currentState = Lifecycle.State.RESUMED
                } catch (e: Throwable) {
                    failed(e, FaceHint.UNAVAILABLE)
                }
            }, app.mainExecutor)
        } catch (e: Throwable) {
            failed(e, FaceHint.UNAVAILABLE)
        }
    }

    private fun analyze(image: ImageProxy) {
        try {
            if (stopped || resultSent) return
            val detector = detector ?: return
            val engine = engine ?: return
            val degrees = image.imageInfo.rotationDegrees
            val timestamp = image.imageInfo.timestamp / 1_000_000L
            val raw = image.toBitmap()
            val frame = if (degrees == 0) raw else Bitmap.createBitmap(
                raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(degrees.toFloat()) }, true,
            ).also { if (it !== raw) raw.recycle() }
            var releaseHere = true
            try {
                val detection = detector.process(InputImage.fromBitmap(frame, 0))
                inFlight.add(detection)
                detection.addOnCompleteListener { inFlight.remove(detection) }
                val faces = try {
                    try {
                        Tasks.await(detection, 3, TimeUnit.SECONDS)
                    } catch (_: java.util.concurrent.TimeoutException) {
                        // One slow frame is skipped, not fatal: the detector may still read it.
                        return
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return
                    }
                } finally {
                    // A timed-out wait doesn't stop the detector. It can still read this bitmap.
                    if (!detection.isComplete) {
                        releaseHere = false
                        detection.addOnCompleteListener(app.mainExecutor) { frame.recycle() }
                    }
                }
                if (!stopped) challenge?.frame(frame, faces, timestamp, engine, ::hint, ::complete)
            } finally {
                if (releaseHere) frame.recycle()
            }
        } catch (e: Throwable) {
            failed(e, FaceHint.ERROR)
        } finally {
            image.close()
        }
    }

    private fun hint(value: FaceHint) {
        if (value == previousHint) return
        previousHint = value
        if (value == FaceHint.MISMATCH || value == FaceHint.TIMEOUT) {
            resultSent = true
            main.post { finish(Result.Failure(value)) }
        } else main.post { if (!stopped) onHint(value) }
    }

    private fun complete(vector: FloatArray) {
        resultSent = true
        if (preview != null) {
            main.post { finish(Result.Captured(vector)) }
            return
        }
        vector.fill(0f)
        val valid = enrollment?.let { store.current(it) } == true
        main.post { finish(if (valid) Result.Matched else Result.Failure(FaceHint.ERROR)) }
    }

    private fun failed(e: Throwable, reason: FaceHint) {
        Log.w("RearFace", "Scan unavailable: " + e.javaClass.simpleName)
        main.post { finish(Result.Failure(reason)) }
    }

    private fun finish(result: Result) {
        val late = SystemClock.elapsedRealtime() >= deadline && deadline > 0
        if ((stopped || late) && result is Result.Captured) result.vector.fill(0f)
        if (stopped) return
        stop()
        onResult(if (late) Result.Failure(FaceHint.TIMEOUT) else result)
    }

    fun stop() {
        if (stopped) return
        stopped = true
        main.removeCallbacks(timeout)
        cases.filterIsInstance<ImageAnalysis>().forEach { it.clearAnalyzer() }
        runCatching { provider?.unbind(*cases.toTypedArray()) }
        if (lifecycle.currentState != Lifecycle.State.INITIALIZED) lifecycle.currentState = Lifecycle.State.DESTROYED
        worker.execute {
            challenge?.reset()
            enrollment?.vector?.fill(0f)
            // Never close the detector while a timed-out detection may still be reading a frame.
            val pending = synchronized(inFlight) { inFlight.toList() }
            for (t in pending) if (!t.isComplete) runCatching { Tasks.await(t, 5, TimeUnit.SECONDS) }
            runCatching { detector?.close() }
            runCatching { engine?.close() }
            detector = null
            engine = null
        }
    }

    companion object {
        private val worker = Executors.newSingleThreadExecutor { Thread(it, "rear-face").apply { isDaemon = true } }
        private var initialized = false
    }
}

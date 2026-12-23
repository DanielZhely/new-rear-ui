// Ported from Kyant0/Backdrop's catalog (Apache-2.0), package
// com.kyant.backdrop.catalog.utils. Two multiplatform seams made Android:
// awaitFrame comes from kotlinx-coroutines-android and the clock is the JVM's.
package com.newrearui.launcher.ui.liquid

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.MutatorMutex
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The thumb's physics: a value that snaps between tabs on a stiff spring, a
 * press progress, a squish scale on each axis, and a velocity the pill reads
 * to lean into a fling. The five springs are the demo's, untouched.
 */
class DampedDragAnimation(
    private val animationScope: CoroutineScope,
    val initialValue: Float,
    val valueRange: ClosedRange<Float>,
    val visibilityThreshold: Float,
    val initialScale: Float,
    val pressedScale: Float,
    val onDragStarted: DampedDragAnimation.(position: Offset) -> Unit,
    val onDragStopped: DampedDragAnimation.() -> Unit,
    val onDrag: DampedDragAnimation.(size: IntSize, dragAmount: Offset) -> Unit,
) {

    private val valueAnimationSpec = spring(1f, 1000f, visibilityThreshold)
    private val velocityAnimationSpec = spring(0.5f, 300f, visibilityThreshold * 10f)
    private val pressProgressAnimationSpec = spring(1f, 1000f, 0.001f)
    private val scaleXAnimationSpec = spring(0.6f, 250f, 0.001f)
    private val scaleYAnimationSpec = spring(0.7f, 250f, 0.001f)

    private val valueAnimation = Animatable(initialValue, visibilityThreshold)
    private val velocityAnimation = Animatable(0f, 5f)
    private val pressProgressAnimation = Animatable(0f, 0.001f)
    private val scaleXAnimation = Animatable(initialScale, 0.001f)
    private val scaleYAnimation = Animatable(initialScale, 0.001f)

    private val mutatorMutex = MutatorMutex()

    private val velocityTracker = VelocityTracker()

    private val valueSpan: Float get() = valueRange.endInclusive - valueRange.start

    val value: Float get() = valueAnimation.value
    val progress: Float get() = if (valueSpan == 0f) 0f else (value - valueRange.start) / valueSpan
    val targetValue: Float get() = valueAnimation.targetValue
    val pressProgress: Float get() = pressProgressAnimation.value
    val scaleX: Float get() = scaleXAnimation.value
    val scaleY: Float get() = scaleYAnimation.value
    val velocity: Float get() = velocityAnimation.value

    val modifier: Modifier = Modifier.pointerInput(Unit) {
        inspectDragGestures(
            onDragStart = { down ->
                onDragStarted(down.position)
                press()
            },
            onDragEnd = {
                onDragStopped()
                release()
            },
            onDragCancel = {
                onDragStopped()
                release()
            },
        ) { _, dragAmount ->
            onDrag(size, dragAmount)
        }
    }

    private var pressJob: Job? = null
    private var valueJob: Job? = null
    private var velocityJob: Job? = null

    fun press() {
        velocityTracker.resetTracking()
        pressJob?.cancel()
        pressJob = animationScope.launch {
            launch { pressProgressAnimation.animateTo(1f, pressProgressAnimationSpec) }
            launch { scaleXAnimation.animateTo(pressedScale, scaleXAnimationSpec) }
            launch { scaleYAnimation.animateTo(pressedScale, scaleYAnimationSpec) }
        }
    }

    fun release() {
        pressJob?.cancel()
        pressJob = animationScope.launch {
            awaitFrame()
            if (value != targetValue) {
                val threshold = (valueSpan * 0.025f).coerceAtLeast(visibilityThreshold)
                // Bounded: the demo waits for the value to settle before the
                // pill shrinks back, and a snap animation that never completes
                // (interrupted by a later one) left the thumb pressed forever.
                val settled = withTimeoutOrNull(RELEASE_WAIT_MS) {
                    snapshotFlow { valueAnimation.value }
                        .filter { abs(it - valueAnimation.targetValue) < threshold }
                        .first()
                }
                if (settled == null) {
                    android.util.Log.w("LiquidTabs", "release: value ${valueAnimation.value} never settled at ${valueAnimation.targetValue}")
                }
            }
            launch { pressProgressAnimation.animateTo(0f, pressProgressAnimationSpec) }
            launch { scaleXAnimation.animateTo(initialScale, scaleXAnimationSpec) }
            launch { scaleYAnimation.animateTo(initialScale, scaleYAnimationSpec) }
        }
    }

    fun updateValue(value: Float) {
        val targetValue = value.coerceIn(valueRange)
        valueJob?.cancel()
        valueJob = animationScope.launch {
            valueAnimation.animateTo(targetValue, valueAnimationSpec) { updateVelocity() }
        }
    }

    fun settleToValue(value: Float) {
        valueJob?.cancel()
        velocityJob?.cancel()
        val targetValue = value.coerceIn(valueRange)
        valueJob = animationScope.launch {
            mutatorMutex.mutate {
                coroutineScope {
                    launch { valueAnimation.animateTo(targetValue, valueAnimationSpec) }
                    if (velocity != 0f) {
                        launch { velocityAnimation.animateTo(0f, velocityAnimationSpec) }
                    }
                }
            }
        }
    }

    fun animateToValue(value: Float) {
        valueJob?.cancel()
        velocityJob?.cancel()
        valueJob = animationScope.launch {
            mutatorMutex.mutate {
                press()
                val targetValue = value.coerceIn(valueRange)
                coroutineScope {
                    launch { valueAnimation.animateTo(targetValue, valueAnimationSpec) }
                    if (velocity != 0f) {
                        launch { velocityAnimation.animateTo(0f, velocityAnimationSpec) }
                    }
                }
                release()
            }
        }
    }

    private companion object {
        const val RELEASE_WAIT_MS = 1200L
    }

    private fun updateVelocity() {
        val span = valueSpan
        if (span == 0f) return
        velocityTracker.addPosition(System.currentTimeMillis(), Offset(value, 0f))
        val targetVelocity = velocityTracker.calculateVelocity().x / span
        velocityJob?.cancel()
        velocityJob = animationScope.launch { velocityAnimation.animateTo(targetVelocity, velocityAnimationSpec) }
    }
}

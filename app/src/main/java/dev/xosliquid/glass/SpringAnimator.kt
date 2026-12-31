package dev.xosliquid.glass

import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

/** A retargetable spring. Compose spring(ratio, stiffness) maps 1:1 onto SpringForce. */
class Spring(
    initial: Float,
    ratio: Float,
    stiffness: Float,
    minChange: Float,
    private val onUpdate: (value: Float, velocity: Float) -> Unit,
) {
    var value = initial
        private set
    var target = initial
        private set

    private val holder = FloatValueHolder(initial)
    private val animation = SpringAnimation(holder).apply {
        spring = SpringForce(initial).setDampingRatio(ratio).setStiffness(stiffness)
        minimumVisibleChange = minChange
        addUpdateListener { _, v, velocity ->
            value = v
            onUpdate(v, velocity)
        }
    }

    fun animateTo(to: Float) {
        target = to
        animation.animateToFinalPosition(to)
    }

    fun snapTo(to: Float) {
        animation.cancel()
        target = to
        value = to
        holder.value = to
        onUpdate(to, 0f)
    }

    /** Adds momentum, for the bounce after a toggle changes state. */
    fun kick(velocity: Float) {
        animation.setStartVelocity(velocity)
        animation.animateToFinalPosition(target)
    }

    fun cancel() = animation.cancel()
}

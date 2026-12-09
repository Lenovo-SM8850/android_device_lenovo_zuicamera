// SPDX-License-Identifier: Apache-2.0

package io.github.miner7222.documenteditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

// An A4-shaped cell that shows a page image fitted inside it, turned by the page rotation.
internal class PageThumbnailView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private var bitmap: Bitmap? = null

    // The angle the spring is heading for. It is not wrapped at 360 so that a turn from 270 to 0
    // continues clockwise.
    private var targetAngle = 0f
    private val angle = FloatValueHolder(0f)
    private val turn = SpringAnimation(angle).apply {
        spring = SpringForce().setStiffness(SPRING_STIFFNESS).setDampingRatio(SPRING_DAMPING)
        addUpdateListener { _, _, _ -> invalidate() }
    }

    init {
        // The rounded background clips the image.
        clipToOutline = true
    }

    fun setBitmap(bitmap: Bitmap?) {
        if (this.bitmap === bitmap) return
        this.bitmap = bitmap
        invalidate()
    }

    fun hasBitmap() = bitmap != null

    // degrees is the page rotation: 0, 90, 180 or 270, clockwise.
    fun setPageRotation(degrees: Int, animate: Boolean) {
        if (!animate || !isLaidOut) {
            turn.cancel()
            targetAngle = degrees.toFloat()
            angle.value = targetAngle
            invalidate()
            return
        }
        // The shortest way round from the current target, which is +90 for one clockwise step.
        var delta = (degrees - targetAngle) % 360
        if (delta > 180) delta -= 360
        if (delta <= -180) delta += 360
        targetAngle += delta
        turn.animateToFinalPosition(targetAngle)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = getDefaultSize(suggestedMinimumWidth, widthMeasureSpec)
        setMeasuredDimension(width, Math.round(width * ASPECT))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val image = bitmap ?: return
        if (image.isRecycled || width == 0 || height == 0) return
        val degrees = angle.value
        val radians = Math.toRadians(degrees.toDouble())
        val sin = Math.abs(Math.sin(radians))
        val cos = Math.abs(Math.cos(radians))
        // The size of the turned image's bounding box decides the scale, so the image shrinks and
        // grows smoothly while it turns.
        val boxWidth = image.width * cos + image.height * sin
        val boxHeight = image.width * sin + image.height * cos
        val scale = minOf(width / boxWidth, height / boxHeight).toFloat()
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.rotate(degrees)
        canvas.scale(scale, scale)
        canvas.drawBitmap(image, -image.width / 2f, -image.height / 2f, paint)
        canvas.restore()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        turn.cancel()
        angle.value = targetAngle
    }

    private companion object {
        // Height over width of A4.
        const val ASPECT = 1.4142f

        // Default spatial spring of the expressive motion scheme.
        const val SPRING_STIFFNESS = 380f
        const val SPRING_DAMPING = 0.8f
    }
}

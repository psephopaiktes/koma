package dev.koma.camera

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.view.TextureView
import android.widget.FrameLayout
import kotlin.math.ceil
import kotlin.math.max

/**
 * A fitted preview can leave areas outside the sensor's field of view. Reuse
 * the same display list for a reduced, defocused background without reading
 * camera pixels back to the CPU or requesting another Camera2 output.
 */
internal class PreviewPane(private val preview: TextureView) : FrameLayout(preview.context) {
    private val original = RenderNode("KOMA preview")
    private val backdrop = RenderNode("KOMA margins").apply {
        setRenderEffect(RenderEffect.createBlurEffect(6f, 6f, Shader.TileMode.CLAMP))
    }
    private val transform = Matrix()
    private val bounds = RectF()

    init {
        addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!canvas.isHardwareAccelerated || !preview.isAvailable || width == 0 || height == 0) {
            super.dispatchDraw(canvas)
            return
        }
        preview.getTransform(transform)
        val w = width.toFloat()
        val h = height.toFloat()
        bounds.set(0f, 0f, w, h)
        transform.mapRect(bounds)
        val cover = max(w / bounds.width(), h / bounds.height())
        if (cover <= 1.001f || !cover.isFinite()) {
            super.dispatchDraw(canvas)
            return
        }
        original.setPosition(0, 0, width, height)
        val front = original.beginRecording()
        try {
            super.dispatchDraw(front)
        } finally {
            original.endRecording()
        }
        val factor = 6f
        backdrop.setPosition(0, 0, ceil(w / factor).toInt(), ceil(h / factor).toInt())
        val back = backdrop.beginRecording()
        try {
            back.scale(1 / factor, 1 / factor)
            back.scale(cover, cover, w / 2, h / 2)
            back.drawRenderNode(original)
        } finally {
            backdrop.endRecording()
        }
        val mark = canvas.save()
        canvas.scale(factor, factor)
        canvas.drawRenderNode(backdrop)
        canvas.restoreToCount(mark)
        canvas.drawRenderNode(original)
    }

    override fun onDetachedFromWindow() {
        backdrop.discardDisplayList()
        original.discardDisplayList()
        super.onDetachedFromWindow()
    }
}

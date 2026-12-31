package com.example.zincdrop

import android.animation.TimeAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.animation.PathInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

private const val DURATION = 4.5f // seconds
private const val LOCK = 1.3f // when the ribbons snap together

@SuppressLint("CustomSplashScreen")
class SplashActivity : Activity() {
    private var navigated = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        }
        val splashView = SplashView(this) { proceedToMain() }.apply {
            setOnClickListener { proceedToMain() }
        }
        setContentView(splashView)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    private fun proceedToMain() {
        if (navigated || isFinishing) return
        navigated = true
        startActivity(Intent(this, MainActivity::class.java))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_OPEN,
                android.R.anim.fade_in,
                android.R.anim.fade_out,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        }
        finish()
    }
}

private class SplashHaptics(context: Context) {
    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            manager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()?.takeIf { it.hasVibrator() }

    private fun pulse(ms: Long, amplitude: Int) {
        val v = vibrator ?: return
        runCatching {
            val safeAmp = amplitude.coerceIn(1, 255)
            v.vibrate(VibrationEffect.createOneShot(ms, safeAmp))
        }
    }

    private fun doubleSnap() {
        val v = vibrator ?: return
        runCatching {
            if (v.hasAmplitudeControl()) {
                val timings = longArrayOf(0, 22, 34, 48)
                val amps = intArrayOf(0, 170, 0, 255)
                v.vibrate(VibrationEffect.createWaveform(timings, amps, -1))
            } else {
                v.vibrate(VibrationEffect.createOneShot(55, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    private fun warpHum() {
        val v = vibrator ?: return
        runCatching {
            if (v.hasAmplitudeControl()) {
                val timings = longArrayOf(0, 45, 25, 65, 20, 95, 18, 120)
                val amps = intArrayOf(0, 45, 0, 85, 0, 135, 0, 195)
                v.vibrate(VibrationEffect.createWaveform(timings, amps, -1))
            } else {
                v.vibrate(VibrationEffect.createOneShot(180, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    private val triggered = mutableSetOf<Int>()

    /**
     * Precision-synced haptic cues aligned with the splash timeline:
     * - 0.18s: soft awakening pulse as tile flips in
     * - 0.55s, 0.85s, 1.08s: rising anticipation ticks as ribbons converge
     * - 1.30s (LOCK): crisp double-hit snap on shockwave flash & sparks
     * - 1.75s, 2.00s, 2.25s, 2.50s: subtle ticks as wordmark letters orbit in
     * - 3.30s: delicate glint sweep tick
     * - 3.92s: rising warp hum leading into the zoom-in exit
     */
    fun update(t: Float) {
        fun once(id: Int, at: Float, block: () -> Unit) {
            if (t >= at && triggered.add(id)) block()
        }
        once(1, 0.18f) { pulse(18, 55) }
        once(2, 0.55f) { pulse(12, 65) }
        once(3, 0.85f) { pulse(14, 100) }
        once(4, 1.08f) { pulse(16, 145) }
        once(5, LOCK) { doubleSnap() }
        once(6, 1.75f) { pulse(9, 40) }
        once(7, 2.00f) { pulse(9, 48) }
        once(8, 2.25f) { pulse(9, 55) }
        once(9, 2.50f) { pulse(10, 62) }
        once(10, 3.30f) { pulse(14, 80) }
        once(11, 3.92f) { warpHum() }
    }

    fun cancel() {
        runCatching { vibrator?.cancel() }
    }
}

private class SplashView(context: Context, private val onDone: () -> Unit) : View(context) {
    private class Star(var x: Float, var y: Float, var z: Float)

    private val dp = resources.displayMetrics.density
    private val haptics = SplashHaptics(context)
    private fun rnd() = Random.nextFloat()
    private val stars = List(700) { Star(rnd() * 2 - 1, rnd() * 2 - 1, rnd().coerceAtLeast(.05f)) }
    private val galaxy = makeGalaxy()
    private val ease = PathInterpolator(.16f, 1f, .3f, 1f)

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeCap = Paint.Cap.ROUND }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 14, 14, 20) }
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint()
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp
        color = 0x30FFFFFF
    }
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val gap = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(12, 12, 18); strokeWidth = 16f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(245, 245, 247)
        textSize = 29 * dp
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = .1f
    }

    private val lower = Path().apply {
        moveTo(516f, 584f)
        lineTo(574f, 633f)
        quadTo(584f, 640f, 596f, 631f)
        lineTo(700f, 540f)
        lineTo(800f, 550f)
        quadTo(795f, 562f, 782f, 576f)
        lineTo(630f, 718f)
        quadTo(607f, 740f, 576f, 740f)
        quadTo(548f, 740f, 530f, 723f)
        lineTo(493f, 691f)
        quadTo(482f, 681f, 483f, 666f)
        lineTo(485f, 634f)
        quadTo(492f, 600f, 516f, 584f)
        close()
    }
    private val upper = Path().apply {
        moveTo(618f, 296f)
        lineTo(560f, 244f)
        quadTo(526f, 208f, 490f, 208f)
        quadTo(456f, 208f, 430f, 232f)
        lineTo(192f, 440f)
        quadTo(157f, 474f, 157f, 522f)
        quadTo(157f, 564f, 185f, 594f)
        lineTo(251f, 664f)
        quadTo(277f, 695f, 316f, 695f)
        quadTo(349f, 696f, 377f, 672f)
        lineTo(660f, 453f)
        quadTo(678f, 449f, 694f, 460f)
        quadTo(716f, 476f, 716f, 500f)
        quadTo(716f, 517f, 701f, 531f)
        lineTo(596f, 631f)
        lineTo(640f, 709f)
        lineTo(774f, 584f)
        quadTo(810f, 550f, 810f, 494f)
        quadTo(809f, 452f, 782f, 424f)
        lineTo(739f, 380f)
        quadTo(719f, 359f, 686f, 359f)
        quadTo(657f, 359f, 636f, 376f)
        lineTo(358f, 593f)
        quadTo(343f, 603f, 326f, 600f)
        quadTo(310f, 599f, 298f, 587f)
        lineTo(265f, 551f)
        quadTo(255f, 538f, 255f, 521f)
        quadTo(255f, 501f, 270f, 488f)
        lineTo(469f, 318f)
        quadTo(480f, 311f, 493f, 312f)
        quadTo(503f, 314f, 511f, 322f)
        lineTo(557f, 368f)
        lineTo(604f, 335f)
        quadTo(617f, 322f, 618f, 296f)
        close()
    }
    private val tile = RectF()
    private val shape = Path()
    private val seg = Path()
    private val camera = Camera()
    private val flip = Matrix()
    private val flash = Paint()
    private val neon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var icon = 0f
    private var t = 0f
    private var done = false
    private val clock = TimeAnimator().apply {
        setTimeListener { _, _, ms -> tick(min(ms / 1000f, .05f)) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        clock.start()
    }

    override fun onDetachedFromWindow() {
        clock.cancel()
        haptics.cancel()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) clock.resume() else clock.pause()
    }

    private fun progress() = (t / DURATION).coerceIn(0f, 1f)
    private fun warp() = (t - DURATION + .4f).coerceIn(0f, 1f).pow(2)
    private fun speed() = .05f + 2f * progress().pow(3) + warp() * 1.5f

    private fun tick(dt: Float) {
        t += dt
        haptics.update(t)
        for (s in stars) {
            s.z -= speed() * dt
            if (s.z <= .04f) {
                s.z += .96f
                s.x = rnd() * 2 - 1
                s.y = rnd() * 2 - 1
            }
        }
        if (t >= DURATION + .5f && !done) {
            done = true
            clock.cancel()
            onDone()
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        icon = min(116 * dp, min(w, h) * .3f)
        val cx = w / 2f
        val cy = h / 2f - 28 * dp
        tile.set(cx - icon / 2, cy - icon / 2, cx + icon / 2, cy + icon / 2)
        flash.shader = RadialGradient(
            cx,
            cy,
            icon * 1.8f,
            0x66BFD8FF,
            0x00BFD8FF,
            Shader.TileMode.CLAMP,
        )
        shape.reset()
        shape.addRoundRect(tile, icon * .23f, icon * .23f, Path.Direction.CW)
        glass.shader = LinearGradient(
            tile.left,
            tile.top,
            tile.right,
            tile.bottom,
            intArrayOf(0x3DFFFFFF, 0x14FFFFFF, 0x1FFFFFFF),
            null,
            Shader.TileMode.CLAMP,
        )
        sheen.shader = LinearGradient(
            -icon * .15f,
            0f,
            icon * .15f,
            0f,
            intArrayOf(0x00FFFFFF, 0x26FFFFFF, 0x00FFFFFF),
            null,
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawColor(Color.BLACK)

        // distant galaxy
        val z = 1 + t * .05f + .4f * progress().pow(3) + warp() * .3f
        val half = min(w, h) * .425f * z
        c.save()
        c.translate(w * (.5f + .27f * z), h * (.5f - .27f * z))
        c.rotate(-29f)
        c.scale(1f, .42f)
        c.rotate(t * 1.7f)
        bitmapPaint.alpha = (128 * (t / 1.4f).coerceIn(0f, 1f)).toInt()
        c.drawBitmap(galaxy, null, RectF(-half, -half, half, half), bitmapPaint)
        c.restore()

        // accelerating stars
        val f = max(w, h) * .35f
        val spd = speed()
        c.save()
        c.translate(w / 2, h / 2)
        c.rotate(t * .7f)
        for (s in stars) {
            val tail = min(s.z + spd * .13f, 1.3f)
            val near = (1 - s.z).coerceIn(0f, 1f)
            line.alpha = (near * 1.5f * 255).toInt().coerceIn(0, 255)
            line.strokeWidth = (.3f + near * near * 1.5f) * dp
            c.drawLine(s.x / tail * f, s.y / tail * f, s.x / s.z * f + .5f, s.y / s.z * f, line)
        }
        c.restore()

        // icon and name
        val appear = ease.getInterpolation(t.coerceIn(0f, 1f))
        val out = ((t - DURATION) / .5f).coerceIn(0f, 1f)
        val cx = tile.centerX()
        val cy = tile.centerY()
        c.save()
        val q = ((t - LOCK) / .9f).coerceIn(0f, 1f)
        if (q > 0f && q < 1f) burst(c, cx, cy, q)
        val pop = if (q < .33f) .12f * sin(PI.toFloat() * q * 3) else 0f
        val zoom = 1 + pop + 5 * out.pow(3) // fly into the logo on exit
        c.scale(zoom, zoom, cx, cy)
        wordmark(c, 1 - out, true)

        c.save()
        c.scale(.88f + .12f * appear, .88f + .12f * appear, cx, cy)
        camera.save()
        camera.setLocation(0f, 0f, -8f * dp)
        camera.rotateY(-80f * (1 - appear))
        camera.getMatrix(flip)
        camera.restore()
        flip.preTranslate(-cx, -cy)
        flip.postTranslate(cx, cy)
        c.concat(flip)
        c.saveLayerAlpha(tile, (255 * appear).toInt())
        c.drawPath(shape, base)
        c.drawPath(shape, glass)
        c.drawPath(shape, rim)
        val join = ease.getInterpolation(((t - .15f) / 1.1f).coerceIn(0f, 1f))
        val d = 60f * (1 - join)
        val k = icon * .66f / 755f
        c.save()
        c.translate(cx, cy)
        c.scale(k, k)
        c.translate(-527.5f, -542.5f)
        val solid = (255 * ((t - 1f) / .35f).coerceIn(0f, 1f)).toInt()
        white.alpha = solid
        gap.alpha = solid
        c.save()
        c.translate(d, d - 1)
        c.scale(1.09f, 1.145f)
        c.drawPath(lower, white)
        c.drawLine(440f, 632f, 620f, 493f, gap)
        light(c, lower, Color.rgb(177, 140, 255))
        c.restore()
        c.save()
        c.translate(-d, -d - 1)
        c.scale(1.09f, 1.145f)
        c.drawPath(upper, white)
        light(c, upper, Color.rgb(90, 210, 255))
        c.restore()
        c.restore()
        val glint = (t - 1.2f) / 1.4f
        if (glint in 0f..1f) {
            c.save()
            c.clipPath(shape)
            c.translate(tile.left - icon * .6f + glint * icon * 2.2f, cy)
            c.rotate(20f)
            c.drawRect(-icon * .15f, -icon, icon * .15f, icon, sheen)
            c.restore()
        }
        c.restore()
        c.restore()

        wordmark(c, 1 - out, false)
        c.restore()

        if (out > 0) c.drawColor(Color.argb((255 * out).toInt(), 0, 0, 0))
    }

    private fun light(c: Canvas, path: Path, color: Int) {
        val measure = PathMeasure(path, false)
        val length = measure.length
        var from = 0f
        var to = ease.getInterpolation(((t - .2f) / 1.1f).coerceIn(0f, 1f))
        var a = 1 - ((t - LOCK) / .3f).coerceIn(0f, 1f)
        if (t > 1.6f) {
            to = ((t - 1.6f) * .7f) % 1f
            from = to - .2f
            a = 1f
        }
        seg.reset()
        measure.getSegment(length * max(from, 0f), length * to, seg, true)
        if (from < 0f) measure.getSegment(length * (1 + from), length, seg, true)
        neon.color = color
        neon.strokeWidth = 34f
        neon.alpha = (70 * a).toInt()
        c.drawPath(seg, neon)
        neon.strokeWidth = 11f
        neon.alpha = (255 * a).toInt()
        c.drawPath(seg, neon)
    }

    private fun wordmark(c: Canvas, fade: Float, behind: Boolean) {
        val name = "zincdrop"
        val widths = FloatArray(name.length)
        text.getTextWidths(name, widths)
        val total = widths.sum()
        val cx = tile.centerX()
        val baseline = tile.bottom + 52 * dp
        val left = cx - total / 2
        var x = left
        for (i in name.indices) {
            val p = ((t - 1f - i * .08f) / 1.6f).coerceIn(0f, 1f)
            val e = p * p * (3 - 2 * p)
            val swing = sin(PI.toFloat() * e)
            val a = (1 - e) * 8
            val mid = x + widths[i] / 2
            x += widths[i]
            if (p <= 0f || (sin(a) < 0 && e < .85f) != behind) continue
            val r = icon * 1.25f * swing
            val px = cx + (mid - cx) * e + cos(a) * r
            val py = tile.centerY() + (baseline - 10 * dp - tile.centerY()) * e + sin(a) * r * .55f
            val s = (.08f + .92f * e) * (1 + .3f * sin(a) * swing)
            c.save()
            c.translate(px, py)
            c.scale(s, s)
            text.color = Color.rgb(174, 174, 178)
            text.alpha = (255 * (p * 5).coerceAtMost(1f) * fade).toInt()
            c.drawText(name, i, i + 1, -widths[i] / 2, 10 * dp, text)
            c.restore()
        }

        val k = (t - 3.3f) / .8f
        if (behind || k <= 0f || k >= 1f) return
        val start = left - 40 * dp + k * (total + 80 * dp)
        val band = Path().apply {
            moveTo(start + 8 * dp, baseline - 36 * dp)
            lineTo(start + 34 * dp, baseline - 36 * dp)
            lineTo(start + 18 * dp, baseline + 12 * dp)
            lineTo(start - 8 * dp, baseline + 12 * dp)
            close()
        }
        c.save()
        c.clipPath(band)
        text.color = Color.WHITE
        text.alpha = (255 * fade).toInt()
        x = left
        for (i in name.indices) {
            c.drawText(name, i, i + 1, x, baseline, text)
            x += widths[i]
        }
        c.restore()
    }

    private fun burst(c: Canvas, cx: Float, cy: Float, q: Float) {
        val e = 1 - (1 - q).pow(3)
        flash.alpha = (255 * (1 - q).pow(2)).toInt()
        c.drawCircle(cx, cy, icon * 1.8f, flash)
        line.alpha = (220 * (1 - q)).toInt()
        line.style = Paint.Style.STROKE
        line.strokeWidth = 1.5f * dp
        c.drawCircle(cx, cy, icon * (.6f + 2.4f * e), line)
        for (i in 0 until 40) {
            val a = i * 2.4f
            val r = icon * (.6f + e * (1.1f + (i % 5) * .35f))
            val tail = r - icon * .3f * (1 - q)
            c.drawLine(cx + cos(a) * tail, cy + sin(a) * tail, cx + cos(a) * r, cy + sin(a) * r, line)
        }
        line.style = Paint.Style.FILL
    }

    private fun makeGalaxy(): Bitmap {
        val bitmap = Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        c.translate(400f, 400f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(
            0f,
            0f,
            240f,
            intArrayOf(
                Color.argb(190, 255, 243, 228),
                Color.argb(50, 180, 185, 255),
                Color.argb(0, 70, 80, 180),
            ),
            floatArrayOf(0f, .25f, 1f),
            Shader.TileMode.CLAMP,
        )
        c.drawCircle(0f, 0f, 240f, p)
        p.shader = null
        repeat(6000) {
            val r = rnd().pow(1.3f)
            val a = (it % 2) * PI.toFloat() + r * 7 + (rnd() - .5f) * (1.3f - r * .5f)
            p.color = Color.HSVToColor(
                ((1 - r) * 190 + 25).toInt(),
                floatArrayOf(215 + rnd() * 55, .2f, 1f),
            )
            val size = rnd() * 1.8f + .4f
            val x = cos(a) * r * 385
            val y = sin(a) * r * 385
            c.drawRect(x, y, x + size, y + size, p)
        }
        return bitmap
    }
}

package us.thisness.sovereigndeck.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.thisness.sovereigndeck.AntigravityAgentActivity
import us.thisness.sovereigndeck.R
import us.thisness.sovereigndeck.shizuku.ShizukuManager
import kotlin.math.abs

/**
 * Floating "See My Screen" Vision & UI Action Agent Orb (TYPE_APPLICATION_OVERLAY).
 *
 * Drag anywhere on screen. Tap to capture the live UI hierarchy + screenshot via
 * Shizuku UID 2000 and open Antigravity Agent Studio pre-loaded with screen context.
 * Long-press the orb to dismiss it cleanly.
 */
class ScreenAgentOverlayService : Service() {

    companion object {
        @Volatile
        private var running: Boolean = false

        fun isRunning(): Boolean = running

        fun start(ctx: Context): Boolean {
            if (!Settings.canDrawOverlays(ctx)) return false
            val i = Intent(ctx, ScreenAgentOverlayService::class.java)
            runCatching { ctx.startService(i) }
            return true
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, ScreenAgentOverlayService::class.java)) }
        }

        fun toggle(ctx: Context): String {
            return if (running) {
                stop(ctx)
                "Screen Agent Orb hidden"
            } else if (!Settings.canDrawOverlays(ctx)) {
                "Enable 'Display over other apps' first (or tap Grant Stack Perms)"
            } else {
                start(ctx)
                "Screen Agent Orb active — tap orb on any app to analyze screen"
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var orbView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    @Volatile
    private var capturing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        running = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        attachOrb()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (orbView == null) {
            attachOrb()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        orbView?.let { v ->
            runCatching { wm?.removeView(v) }
        }
        orbView = null
        super.onDestroy()
    }

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()

    private fun attachOrb() {
        val sizePx = dp(52f)
        val container = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E61A233A"))
                setStroke(dp(2f), Color.parseColor("#FF79B8FF"))
            }
            elevation = dp(8f).toFloat()
            contentDescription = "Antigravity Screen Agent Orb"
        }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_ask)
            setColorFilter(Color.parseColor("#FF9CCBFF"))
            val pad = dp(12f)
            setPadding(pad, pad, pad, pad)
        }
        container.addView(
            icon,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val dm = resources.displayMetrics
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dm.widthPixels - sizePx - dp(12f)
            y = (dm.heightPixels * 0.42f).toInt()
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var longPressed = false
        val longPressRunnable = Runnable {
            if (!moved) {
                longPressed = true
                Toast.makeText(applicationContext, "Screen Agent Orb closed", Toast.LENGTH_SHORT).show()
                stopSelf()
            }
        }

        container.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    longPressed = false
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start()
                    mainHandler.postDelayed(longPressRunnable, 650L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (abs(dx) > dp(6f) || abs(dy) > dp(6f)) {
                        moved = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    params.x = (startX + dx).coerceIn(0, dm.widthPixels - sizePx)
                    params.y = (startY + dy).coerceIn(dp(24f), dm.heightPixels - sizePx - dp(24f))
                    runCatching { wm?.updateViewLayout(container, params) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                    if (ev.actionMasked == MotionEvent.ACTION_UP && !moved && !longPressed) {
                        captureAndOpenAgent()
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            wm?.addView(container, params)
            orbView = container
            layoutParams = params
        }.onFailure {
            stopSelf()
        }
    }

    private fun captureAndOpenAgent() {
        if (capturing) return
        capturing = true
        val view = orbView
        scope.launch {
            try {
                // Hide the orb momentarily so the screenshot is unobstructed
                view?.visibility = View.INVISIBLE
                delay(140L)
                val snap = withContext(Dispatchers.IO) {
                    ShizukuManager.get(applicationContext).captureScreenSnapshot()
                }
                view?.visibility = View.VISIBLE

                val ok = snap.optBoolean("ok", false)
                val summary = snap.optString("summary", "").trim()
                val pngPath = snap.optString("screenshot_path", "")
                val fgPkg = snap.optString("foreground_package", "")
                val err = snap.optString("error", "")

                if (!ok && summary.isBlank()) {
                    Toast.makeText(
                        applicationContext,
                        "Screen capture needs Shizuku UID 2000 (${err.ifBlank { "offline" }})",
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@launch
                }

                val launch = Intent(applicationContext, AntigravityAgentActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("screen_context", summary)
                    putExtra("screen_png", pngPath)
                    putExtra("screen_package", fgPkg)
                }
                startActivity(launch)
            } finally {
                view?.visibility = View.VISIBLE
                capturing = false
            }
        }
    }
}

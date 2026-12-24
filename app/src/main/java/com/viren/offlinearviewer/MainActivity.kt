package com.viren.offlinearviewer

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.google.ar.core.ArCoreApk
import com.google.ar.core.AugmentedImage
import com.google.ar.core.AugmentedImageDatabase
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.ImageInsufficientQualityException
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.viren.offlinearviewer.data.ArExperience
import com.viren.offlinearviewer.data.ExperienceRegistry
import com.viren.offlinearviewer.databinding.ActivityMainBinding
import com.viren.offlinearviewer.gl.BackgroundRenderer
import com.viren.offlinearviewer.gl.DisplayRotationHelper
import com.viren.offlinearviewer.gl.LiquidGlassBackdropRenderer
import com.viren.offlinearviewer.gl.VideoPlaneRenderer
import com.viren.offlinearviewer.ui.LiquidGlassDrawable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class MainActivity : AppCompatActivity(), GLSurfaceView.Renderer {

    private lateinit var binding: ActivityMainBinding
    private lateinit var registry: ExperienceRegistry
    private lateinit var displayRotationHelper: DisplayRotationHelper

    private val backgroundRenderer = BackgroundRenderer()
    private val liquidGlassBackdropRenderer = LiquidGlassBackdropRenderer()
    private val videoPlaneRenderer = VideoPlaneRenderer()

    private lateinit var statusPillGlass: LiquidGlassDrawable
    private lateinit var lockedChipGlass: LiquidGlassDrawable
    private lateinit var clearChipGlass: LiquidGlassDrawable
    private lateinit var modePillGlass: LiquidGlassDrawable
    private lateinit var playbackPillGlass: LiquidGlassDrawable
    private lateinit var messageCardGlass: LiquidGlassDrawable
    private lateinit var messageBadgeGlass: LiquidGlassDrawable
    private lateinit var permissionCtaGlass: LiquidGlassDrawable
    private lateinit var modeLensAllGlass: LiquidGlassDrawable
    private lateinit var modeLensQrGlass: LiquidGlassDrawable
    private lateinit var pausedIconGlass: LiquidGlassDrawable
    private lateinit var mutedIconGlass: LiquidGlassDrawable

    private val surfaceGlassDrawables = ArrayList<LiquidGlassDrawable>()
    private var liveBackdropNotified = false
    private var modeSlideAnimator: ValueAnimator? = null
    private var statusPulseAnimator: ValueAnimator? = null
    private var statusGlowColor = 0xFF94A3B8.toInt()
    private var statusGlowStrength = 0f
    private var preDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private val glOriginBuf = IntArray(2)
    private val viewLocBuf = IntArray(2)
    private var lastPanelsSignature = ""

    private val mainHandler = Handler(Looper.getMainLooper())
    private val dbExecutor = Executors.newSingleThreadExecutor()

    private val sessionLock = Any()
    private var session: Session? = null
    @Volatile
    private var databaseReady = false
    @Volatile
    private var isDatabaseBuilding = false
    private var installRequested = false
    private var permissionPromptShown = false
    private var openSettingsOnPermissionClick = false
    private var splashFinished = false
    private var pendingCameraPermissionRequest = false

    // QR scanning (offline bundled ML Kit model)
    private lateinit var barcodeScanner: BarcodeScanner
    private val qrScanInFlight = AtomicBoolean(false)
    @Volatile
    private var lastQrScanMs = 0L
    @Volatile
    private var qrModeEnabled = false
    @Volatile
    private var lockedExperienceId: String? = null
    @Volatile
    private var unknownQrBannerUntilMs = 0L

    // Video playback state (mutated on main thread)
    private var videoSurface: Surface? = null
    private var mediaPlayer: MediaPlayer? = null
    private var loadedExperienceId: String? = null
    private var isPlayerPrepared = false
    private var isPlayerPreparing = false
    private var isMuted = false
    private var userPaused = false
    @Volatile
    private var videoAspectRatio = 16f / 9f
    @Volatile
    private var currentlyTracking = false
    private var lastSeenMs = 0L
    private var pendingLostPause = false
    @Volatile
    private var estimatingUntilMs = 0L
    @Volatile
    private var estimatingTitle: String? = null
    @Volatile
    private var estimatingHintActive = false

    // Reusable GL matrices & frustum projection buffers
    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val viewProjMatrix = FloatArray(16)
    private val poseMatrix = FloatArray(16)
    private val cornerLocal = FloatArray(4)
    private val cornerWorld = FloatArray(4)
    private val cornerClip = FloatArray(4)
    private var lastLoggedTrackingKey = ""
    private var lastLoggedExtentX = -1f
    private var lastLoggedExtentZ = -1f

    private var lastUiStatusKey: String = ""

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            openSettingsOnPermissionClick = false
            binding.messageOverlay.visibility = View.GONE
            resumeArSession()
        } else if (!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            openSettingsOnPermissionClick = true
            binding.btnPermission.setText(R.string.open_settings)
            showMessage(getString(R.string.status_camera_settings), showButton = true)
        } else {
            openSettingsOnPermissionClick = false
            binding.btnPermission.setText(R.string.grant_camera)
            showMessage(getString(R.string.status_camera_needed), showButton = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySystemBarInsets()
        setupLiquidGlassTheme()
        installGlassBackdropSync()

        registry = ExperienceRegistry.loadFromAssets(this)
        Log.i(TAG, "Loaded ${registry.experiences.size} offline AR experience(s)")

        displayRotationHelper = DisplayRotationHelper(this)

        val qrOptions = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        barcodeScanner = BarcodeScanning.getClient(qrOptions)

        binding.glSurfaceView.apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(this@MainActivity)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }

        setupControls()
        updateModeButtons(animate = false)
        updatePlaybackControlsUi()
        startStatusGlowPulse()

        binding.modePill.post { updateModeIndicator(animate = false) }

        binding.splashOverlay.start {
            splashFinished = true
            if (pendingCameraPermissionRequest) {
                pendingCameraPermissionRequest = false
                if (!hasCameraPermission()) {
                    permissionPromptShown = true
                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                }
            }
        }
    }

    private fun applySystemBarInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.topHud.setPadding(
                dp(18),
                safe.top + dp(12),
                dp(18),
                0
            )
            binding.bottomHud.translationY = -safe.bottom.toFloat()
            binding.splashOverlay.setBottomInset(safe.bottom)
            syncGlassPanelsToGl()
            insets
        }
    }

    private fun setupLiquidGlassTheme() {
        val d = resources.displayMetrics.density
        liquidGlassBackdropRenderer.setDensity(d)

        fun surface(radiusDp: Float, strokeDp: Float = 1.05f): LiquidGlassDrawable =
            LiquidGlassDrawable(
                style = LiquidGlassDrawable.Style.SURFACE,
                cornerRadiusPx = radiusDp * d,
                strokeWidthPx = strokeDp * d,
                density = d
            ).also { surfaceGlassDrawables.add(it) }

        statusPillGlass = surface(28f)
        lockedChipGlass = surface(24f)
        modePillGlass = surface(26f)
        playbackPillGlass = surface(30f)
        messageCardGlass = surface(28f, strokeDp = 1.15f)

        clearChipGlass = LiquidGlassDrawable(
            LiquidGlassDrawable.Style.CHIP_ACCENT,
            cornerRadiusPx = 16f * d,
            strokeWidthPx = 0.9f * d,
            density = d
        )
        messageBadgeGlass = LiquidGlassDrawable(
            LiquidGlassDrawable.Style.BADGE_CIRCLE,
            cornerRadiusPx = 28f * d,
            strokeWidthPx = 1.15f * d,
            density = d
        )
        permissionCtaGlass = LiquidGlassDrawable(
            LiquidGlassDrawable.Style.PRIMARY_CTA,
            cornerRadiusPx = 24f * d,
            strokeWidthPx = 1.1f * d,
            density = d
        )
        modeLensAllGlass = LiquidGlassDrawable(
            LiquidGlassDrawable.Style.ACTIVE_LENS_ALL,
            cornerRadiusPx = 20f * d,
            strokeWidthPx = 1.0f * d,
            density = d
        )
        modeLensQrGlass = LiquidGlassDrawable(
            LiquidGlassDrawable.Style.ACTIVE_LENS_QR,
            cornerRadiusPx = 20f * d,
            strokeWidthPx = 1.0f * d,
            density = d
        )
        pausedIconGlass = LiquidGlassDrawable(
            LiquidGlassDrawable.Style.ICON_ACTIVE_AMBER,
            cornerRadiusPx = 22f * d,
            strokeWidthPx = 1.0f * d,
            density = d
        )
        mutedIconGlass = LiquidGlassDrawable(
            LiquidGlassDrawable.Style.ICON_ACTIVE_MUTED,
            cornerRadiusPx = 22f * d,
            strokeWidthPx = 1.0f * d,
            density = d
        )

        binding.statusPill.background = statusPillGlass
        binding.lockedChip.background = lockedChipGlass
        binding.btnClearFilter.background = clearChipGlass
        binding.modePill.background = modePillGlass
        binding.playbackPill.background = playbackPillGlass
        binding.messageOverlay.background = messageCardGlass
        binding.messageBadge.background = messageBadgeGlass
        binding.btnPermission.background = permissionCtaGlass
        binding.modeIndicator.background = modeLensAllGlass

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val obsidianShadow = 0xCC020814.toInt()
            val cyanShadow = 0x990284C7.toInt()
            listOf(
                binding.statusPill,
                binding.lockedChip,
                binding.modePill,
                binding.playbackPill,
                binding.messageOverlay
            ).forEach { view ->
                view.outlineAmbientShadowColor = obsidianShadow
                view.outlineSpotShadowColor = obsidianShadow
            }
            binding.btnPermission.outlineAmbientShadowColor = cyanShadow
            binding.btnPermission.outlineSpotShadowColor = cyanShadow
            binding.modeIndicator.outlineAmbientShadowColor = cyanShadow
            binding.modeIndicator.outlineSpotShadowColor = cyanShadow
        }
    }

    private fun installGlassBackdropSync() {
        val listener = ViewTreeObserver.OnPreDrawListener {
            syncGlassPanelsToGl()
            true
        }
        preDrawListener = listener
        binding.rootContainer.viewTreeObserver.addOnPreDrawListener(listener)
    }

    private fun syncGlassPanelsToGl() {
        val glView = binding.glSurfaceView
        if (glView.width <= 0 || glView.height <= 0) return
        glView.getLocationInWindow(glOriginBuf)
        val ox = glOriginBuf[0].toFloat()
        val oy = glOriginBuf[1].toFloat()
        val d = resources.displayMetrics.density

        val panels = ArrayList<LiquidGlassBackdropRenderer.GlassPanel>(5)
        val sig = StringBuilder(96)

        fun collect(view: View, radiusDp: Float, r: Float, g: Float, b: Float, strength: Float) {
            if (view.visibility != View.VISIBLE || view.alpha <= 0.01f || view.width <= 0 || view.height <= 0) {
                return
            }
            view.getLocationInWindow(viewLocBuf)
            val left = viewLocBuf[0] - ox
            val top = viewLocBuf[1] - oy
            val right = left + view.width
            val bottom = top + view.height
            val rad = radiusDp * d
            val alpha = view.alpha
            panels.add(
                LiquidGlassBackdropRenderer.GlassPanel(
                    leftPx = left,
                    topPx = top,
                    rightPx = right,
                    bottomPx = bottom,
                    cornerRadiusPx = rad,
                    alpha = alpha,
                    accentR = r,
                    accentG = g,
                    accentB = b,
                    accentStrength = strength
                )
            )
            sig.append(left.toInt()).append(',')
                .append(top.toInt()).append(',')
                .append(right.toInt()).append(',')
                .append(bottom.toInt()).append(',')
                .append((alpha * 100).toInt()).append(',')
                .append((strength * 100).toInt()).append(',')
                .append((r * 255).toInt()).append(',')
                .append((g * 255).toInt()).append(',')
                .append((b * 255).toInt()).append(';')
        }

        val sr = Color.red(statusGlowColor) / 255f
        val sg = Color.green(statusGlowColor) / 255f
        val sb = Color.blue(statusGlowColor) / 255f
        collect(binding.statusPill, 28f, sr, sg, sb, statusGlowStrength)
        collect(binding.lockedChip, 24f, 0.49f, 0.83f, 0.99f, 0.42f)
        collect(binding.modePill, 26f, 0.22f, 0.74f, 0.97f, 0.22f)
        collect(binding.playbackPill, 30f, 0.22f, 0.74f, 0.97f, 0.16f)
        collect(binding.messageOverlay, 28f, 0.22f, 0.74f, 0.97f, 0.28f)

        val newSig = sig.toString()
        if (newSig != lastPanelsSignature) {
            lastPanelsSignature = newSig
            liquidGlassBackdropRenderer.updatePanels(panels.toTypedArray())
        }
    }

    private fun applyLiveBackdropMode(enabled: Boolean) {
        for (glass in surfaceGlassDrawables) {
            glass.setHasLiveBackdrop(enabled)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachGlassPressFeedback(view: View, pressedScale: Float = 0.92f) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate()
                        .scaleX(pressedScale)
                        .scaleY(pressedScale)
                        .setDuration(90L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(180L)
                        .setInterpolator(FastOutSlowInInterpolator())
                        .start()
                }
            }
            false
        }
    }

    private fun startStatusGlowPulse() {
        if (statusPulseAnimator?.isRunning == true) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()) {
            binding.statusDotGlow.alpha = 0.75f
            return
        }
        statusPulseAnimator = ValueAnimator.ofFloat(0.45f, 1.0f).apply {
            duration = 1400L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                binding.statusDotGlow.alpha = v
                val s = 0.88f + 0.22f * v
                binding.statusDotGlow.scaleX = s
                binding.statusDotGlow.scaleY = s
            }
            start()
        }
    }

    private fun setupControls() {
        binding.btnPermission.setOnClickListener {
            if (openSettingsOnPermissionClick) {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                }
                startActivity(intent)
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }

        attachGlassPressFeedback(binding.btnPermission, 0.96f)
        attachGlassPressFeedback(binding.btnClearFilter, 0.93f)
        attachGlassPressFeedback(binding.btnPlayPause, 0.88f)
        attachGlassPressFeedback(binding.btnReplay, 0.88f)
        attachGlassPressFeedback(binding.btnAudio, 0.88f)

        binding.btnModeAll.setOnClickListener {
            if (!qrModeEnabled && lockedExperienceId == null) return@setOnClickListener
            qrModeEnabled = false
            lockedExperienceId = null
            unknownQrBannerUntilMs = 0L
            clearEstimatingHint()
            updateModeButtons(animate = true)
            refreshHudForIdleState()
        }

        binding.btnModeQr.setOnClickListener {
            if (qrModeEnabled) return@setOnClickListener
            qrModeEnabled = true
            clearEstimatingHint()
            updateModeButtons(animate = true)
            refreshHudForIdleState()
        }

        binding.btnClearFilter.setOnClickListener {
            lockedExperienceId = null
            unknownQrBannerUntilMs = 0L
            clearEstimatingHint()
            updateModeButtons(animate = true)
            refreshHudForIdleState()
        }

        binding.btnPlayPause.setOnClickListener {
            val mp = mediaPlayer ?: return@setOnClickListener
            if (!isPlayerPrepared) return@setOnClickListener
            if (mp.isPlaying) {
                userPaused = true
                mp.pause()
                loadedExperienceId?.let { id ->
                    val title = registry.findById(id)?.title ?: id
                    setStatus(getString(R.string.status_paused, title), R.color.status_warn)
                }
            } else {
                userPaused = false
                mp.start()
                loadedExperienceId?.let { id ->
                    val title = registry.findById(id)?.title ?: id
                    setStatus(getString(R.string.status_tracking, title), R.color.status_tracking)
                }
            }
            updatePlaybackControlsUi()
        }

        binding.btnReplay.setOnClickListener {
            val mp = mediaPlayer ?: return@setOnClickListener
            if (!isPlayerPrepared) return@setOnClickListener
            userPaused = false
            mp.seekTo(0)
            if (!mp.isPlaying) mp.start()
            binding.btnReplay.animate()
                .rotationBy(-360f)
                .setDuration(420L)
                .setInterpolator(DecelerateInterpolator())
                .start()
            loadedExperienceId?.let { id ->
                if (currentlyTracking) {
                    val title = registry.findById(id)?.title ?: id
                    setStatus(getString(R.string.status_tracking, title), R.color.status_tracking)
                }
            }
            updatePlaybackControlsUi()
        }

        binding.btnAudio.setOnClickListener {
            isMuted = !isMuted
            val vol = if (isMuted) 0f else 1f
            mediaPlayer?.setVolume(vol, vol)
            updatePlaybackControlsUi()
        }
    }

    private fun updateModeButtons(animate: Boolean = false) {
        val activeColor = ContextCompat.getColor(this, R.color.text_primary)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_secondary)

        if (qrModeEnabled) {
            binding.textModeQr.setTextColor(activeColor)
            ImageViewCompat.setImageTintList(binding.iconModeQr, ColorStateList.valueOf(activeColor))
            binding.textModeAll.setTextColor(inactiveColor)
            ImageViewCompat.setImageTintList(
                binding.iconModeAll,
                ColorStateList.valueOf(inactiveColor)
            )
            binding.modeIndicator.background = modeLensQrGlass
        } else {
            binding.textModeAll.setTextColor(activeColor)
            ImageViewCompat.setImageTintList(
                binding.iconModeAll,
                ColorStateList.valueOf(activeColor)
            )
            binding.textModeQr.setTextColor(inactiveColor)
            ImageViewCompat.setImageTintList(
                binding.iconModeQr,
                ColorStateList.valueOf(inactiveColor)
            )
            binding.modeIndicator.background = modeLensAllGlass
        }

        updateModeIndicator(animate)

        val locked = lockedExperienceId?.let { registry.findById(it) }
        if (locked != null) {
            val wasHidden = binding.lockedChip.visibility != View.VISIBLE
            binding.lockedChipText.text = locked.title
            binding.lockedChip.visibility = View.VISIBLE
            if (wasHidden) {
                binding.lockedChip.alpha = 0f
                binding.lockedChip.translationY = -dp(6).toFloat()
                binding.lockedChip.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(220L)
                    .setInterpolator(FastOutSlowInInterpolator())
                    .start()
            }
        } else {
            binding.lockedChip.animate().cancel()
            binding.lockedChip.visibility = View.GONE
            binding.lockedChip.alpha = 1f
            binding.lockedChip.translationY = 0f
        }

        val showReticle = qrModeEnabled && locked == null && !currentlyTracking
        if (showReticle) {
            val wasHidden = binding.qrReticle.visibility != View.VISIBLE
            binding.qrReticle.visibility = View.VISIBLE
            if (wasHidden) {
                binding.qrReticle.alpha = 0f
                binding.qrReticle.scaleX = 0.92f
                binding.qrReticle.scaleY = 0.92f
                binding.qrReticle.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(260L)
                    .setInterpolator(FastOutSlowInInterpolator())
                    .start()
            }
        } else {
            binding.qrReticle.animate().cancel()
            binding.qrReticle.visibility = View.GONE
        }
    }

    private fun updateModeIndicator(animate: Boolean) {
        val targetView = if (qrModeEnabled) binding.btnModeQr else binding.btnModeAll
        if (targetView.width <= 0 || targetView.height <= 0) {
            binding.modePill.post { updateModeIndicator(animate = false) }
            return
        }
        val indicator = binding.modeIndicator
        val targetX = targetView.left.toFloat()
        val targetW = targetView.width
        val targetH = targetView.height
        val lp = indicator.layoutParams
        if (lp.height != targetH) {
            lp.height = targetH
            indicator.layoutParams = lp
        }

        modeSlideAnimator?.cancel()
        if (!animate) {
            indicator.translationX = targetX
            if (lp.width != targetW) {
                lp.width = targetW
                indicator.layoutParams = lp
            }
            return
        }

        val startX = indicator.translationX
        val startW = lp.width.takeIf { it > 0 } ?: indicator.width
        modeSlideAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 250L
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                indicator.translationX = startX + (targetX - startX) * t
                val w = (startW + (targetW - startW) * t).toInt()
                if (indicator.layoutParams.width != w) {
                    indicator.layoutParams.width = w
                    indicator.requestLayout()
                }
            }
            start()
        }
    }

    private fun updatePlaybackControlsUi() {
        val isReady = isPlayerPrepared
        val isPlaying = isReady && (mediaPlayer?.isPlaying == true)
        val isPausedByUser = isReady && userPaused && !isPlaying

        binding.btnPlayPause.setImageResource(
            if (isPlaying) R.drawable.ic_lucide_pause else R.drawable.ic_lucide_play
        )
        binding.btnPlayPause.isEnabled = isReady
        binding.btnReplay.isEnabled = isReady

        val targetAlpha = if (isReady) 1f else 0.42f
        binding.btnPlayPause.animate().alpha(targetAlpha).setDuration(180L).start()
        binding.btnReplay.animate().alpha(targetAlpha).setDuration(180L).start()

        if (isPausedByUser) {
            binding.btnPlayPause.background = pausedIconGlass
            ImageViewCompat.setImageTintList(
                binding.btnPlayPause,
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_warn))
            )
        } else {
            binding.btnPlayPause.background = null
            ImageViewCompat.setImageTintList(
                binding.btnPlayPause,
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.text_primary))
            )
        }

        binding.btnAudio.setImageResource(
            if (isMuted) R.drawable.ic_lucide_volume_x else R.drawable.ic_lucide_volume_2
        )
        if (isMuted) {
            binding.btnAudio.background = mutedIconGlass
            ImageViewCompat.setImageTintList(
                binding.btnAudio,
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_muted))
            )
        } else {
            binding.btnAudio.background = null
            ImageViewCompat.setImageTintList(
                binding.btnAudio,
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.text_primary))
            )
        }
    }

    private fun refreshHudForIdleState() {
        if (!databaseReady) {
            setStatus(getString(R.string.status_initializing), R.color.status_init)
            return
        }
        val locked = lockedExperienceId?.let { registry.findById(it) }
        val activeEstimateTitle = if (SystemClock.elapsedRealtime() < estimatingUntilMs) {
            estimatingTitle
        } else {
            null
        }
        when {
            activeEstimateTitle != null -> {
                setStatus(
                    getString(R.string.status_estimating_size, activeEstimateTitle),
                    R.color.status_warn
                )
            }
            locked != null -> {
                setStatus(getString(R.string.status_target_locked, locked.title), R.color.status_qr)
            }
            qrModeEnabled -> {
                setStatus(getString(R.string.status_ready_qr), R.color.status_qr)
            }
            else -> {
                setStatus(getString(R.string.status_ready_all), R.color.status_idle)
            }
        }
        updateModeButtons(animate = true)
    }

    private fun clearEstimatingHint() {
        estimatingUntilMs = 0L
        estimatingTitle = null
        estimatingHintActive = false
    }

    private fun setStatus(message: String, colorRes: Int) {
        val key = "$message|$colorRes"
        if (key == lastUiStatusKey) return
        lastUiStatusKey = key
        binding.statusText.text = message

        val resolvedColor = ContextCompat.getColor(this, colorRes)
        val dot = binding.statusDot.background
        if (dot is GradientDrawable) {
            dot.setColor(resolvedColor)
        }
        val glow = binding.statusDotGlow.background
        if (glow is GradientDrawable) {
            val outer = ColorUtils.setAlphaComponent(resolvedColor, 0x7A)
            val transparent = ColorUtils.setAlphaComponent(resolvedColor, 0x00)
            glow.colors = intArrayOf(outer, transparent)
        }

        val strength = when (colorRes) {
            R.color.status_tracking -> 0.85f
            R.color.status_qr -> 0.65f
            R.color.status_warn -> 0.72f
            R.color.status_idle -> 0.35f
            else -> 0.12f
        }
        statusGlowColor = resolvedColor
        statusGlowStrength = strength
        statusPillGlass.setAccentGlow(resolvedColor, strength)
        syncGlassPanelsToGl()
    }

    private fun showMessage(text: String, showButton: Boolean) {
        val isCameraPrompt = showButton
        binding.messageTitle.setText(
            if (isCameraPrompt) R.string.overlay_title_camera else R.string.overlay_title_notice
        )
        binding.messageIcon.setImageResource(
            if (isCameraPrompt) R.drawable.ic_lucide_camera else R.drawable.ic_lucide_circle_alert
        )
        val iconTint = if (isCameraPrompt) 0xFFE0F2FE.toInt() else 0xFFFDE68A.toInt()
        ImageViewCompat.setImageTintList(binding.messageIcon, ColorStateList.valueOf(iconTint))
        binding.messageText.text = text
        binding.btnPermission.visibility = if (showButton) View.VISIBLE else View.GONE
        binding.messageOverlay.visibility = View.VISIBLE
        binding.splashOverlay.notifyEngineReady()
        syncGlassPanelsToGl()
    }

    override fun onResume() {
        super.onResume()
        if (!hasCameraPermission()) {
            if (!permissionPromptShown) {
                if (!splashFinished) {
                    pendingCameraPermissionRequest = true
                    binding.splashOverlay.notifyEngineReady()
                    return
                }
                permissionPromptShown = true
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            } else if (!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                openSettingsOnPermissionClick = true
                binding.btnPermission.setText(R.string.open_settings)
                showMessage(getString(R.string.status_camera_settings), showButton = true)
            } else {
                openSettingsOnPermissionClick = false
                binding.btnPermission.setText(R.string.grant_camera)
                showMessage(getString(R.string.status_camera_needed), showButton = true)
            }
            return
        }
        openSettingsOnPermissionClick = false
        binding.messageOverlay.visibility = View.GONE
        resumeArSession()
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun resumeArSession() {
        try {
            if (session == null) {
                when (ArCoreApk.getInstance().requestInstall(this, !installRequested)) {
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                        installRequested = true
                        return
                    }
                    ArCoreApk.InstallStatus.INSTALLED -> Unit
                }

                val newSession = Session(this)
                val baseConfig = Config(newSession).apply {
                    focusMode = Config.FocusMode.AUTO
                    updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    planeFindingMode = Config.PlaneFindingMode.DISABLED
                    lightEstimationMode = Config.LightEstimationMode.DISABLED
                    depthMode = Config.DepthMode.DISABLED
                }
                newSession.configure(baseConfig)

                synchronized(sessionLock) {
                    session = newSession
                }
                buildAugmentedImageDatabaseAsync(newSession)
            }

            synchronized(sessionLock) {
                session?.resume()
            }
            binding.glSurfaceView.onResume()
            displayRotationHelper.onResume()

            if (currentlyTracking && isPlayerPrepared && !userPaused) {
                mediaPlayer?.start()
            }
        } catch (e: UnavailableArcoreNotInstalledException) {
            showMessage("Google Play Services for AR is required for ARCore tracking.", false)
            Log.e(TAG, "ARCore not installed", e)
        } catch (e: UnavailableDeviceNotCompatibleException) {
            showMessage("This device does not support ARCore Augmented Images.", false)
            Log.e(TAG, "Device incompatible with ARCore", e)
        } catch (e: UnavailableSdkTooOldException) {
            showMessage("Please update Google Play Services for AR.", false)
            Log.e(TAG, "ARCore SDK too old", e)
        } catch (e: UnavailableException) {
            showMessage("Unable to start ARCore: ${e.message}", false)
            Log.e(TAG, "ARCore unavailable", e)
        } catch (e: CameraNotAvailableException) {
            showMessage("Camera is unavailable. Close other camera apps and retry.", false)
            Log.e(TAG, "Camera unavailable", e)
            synchronized(sessionLock) {
                session = null
            }
        }
    }

    private fun buildAugmentedImageDatabaseAsync(targetSession: Session) {
        if (isDatabaseBuilding) return
        isDatabaseBuilding = true
        mainHandler.post {
            setStatus(getString(R.string.status_initializing), R.color.status_init)
        }

        dbExecutor.execute {
            val loadedNames = ArrayList<String>()
            val failures = ArrayList<String>()
            try {
                val db = AugmentedImageDatabase(targetSession)
                for (exp in registry.experiences) {
                    try {
                        val rawBitmap = assets.open(exp.imageAsset).use { stream ->
                            BitmapFactory.decodeStream(stream)
                        } ?: error("Failed to decode ${exp.imageAsset}")

                        // Convert to opaque ARGB_8888 bitmap for reliable ARCore feature extraction.
                        val opaque = Bitmap.createBitmap(
                            rawBitmap.width,
                            rawBitmap.height,
                            Bitmap.Config.ARGB_8888
                        )
                        val canvas = Canvas(opaque)
                        canvas.drawColor(Color.WHITE)
                        canvas.drawBitmap(rawBitmap, 0f, 0f, null)
                        if (opaque !== rawBitmap) rawBitmap.recycle()

                        val fixedWidth = exp.physicalWidthMeters
                        val index = if (fixedWidth != null) {
                            db.addImage(exp.id, opaque, fixedWidth)
                        } else {
                            // Omit width so ARCore auto-estimates the real-world target size.
                            db.addImage(exp.id, opaque)
                        }
                        opaque.recycle()
                        loadedNames.add("${exp.id} (#$index)")
                        val sizeMode = fixedWidth?.let { "${it}m fixed" } ?: "auto-size"
                        Log.i(TAG, "Registered AR target '${exp.id}' -> index $index ($sizeMode)")
                    } catch (q: ImageInsufficientQualityException) {
                        failures.add("${exp.id}: insufficient visual detail")
                        Log.e(TAG, "Insufficient image quality for ${exp.id}", q)
                    } catch (e: Exception) {
                        failures.add("${exp.id}: ${e.message}")
                        Log.e(TAG, "Failed adding target ${exp.id}", e)
                    }
                }

                synchronized(sessionLock) {
                    if (session === targetSession) {
                        val updatedConfig = targetSession.config.apply {
                            augmentedImageDatabase = db
                        }
                        targetSession.configure(updatedConfig)
                        databaseReady = true
                    }
                }

                mainHandler.post {
                    if (loadedNames.isEmpty()) {
                        showMessage(
                            "No AR target images could be loaded:\n${failures.joinToString("\n")}",
                            false
                        )
                    } else {
                        if (failures.isNotEmpty()) {
                            Log.w(TAG, "Some targets failed: $failures")
                        }
                        refreshHudForIdleState()
                        binding.splashOverlay.notifyEngineReady()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to build AugmentedImageDatabase", e)
                mainHandler.post {
                    showMessage("Failed to load offline targets: ${e.message}", false)
                }
            } finally {
                isDatabaseBuilding = false
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // Pause GLSurfaceView before ARCore session to prevent GL/ARCore deadlock.
        currentlyTracking = false
        pendingLostPause = false
        clearEstimatingHint()
        lastLoggedTrackingKey = ""
        lastLoggedExtentX = -1f
        lastLoggedExtentZ = -1f
        binding.glSurfaceView.onPause()
        displayRotationHelper.onPause()
        mediaPlayer?.let { mp ->
            if (isPlayerPrepared && mp.isPlaying) {
                mp.pause()
            }
        }
        synchronized(sessionLock) {
            session?.pause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        preDrawListener?.let { listener ->
            if (binding.rootContainer.viewTreeObserver.isAlive) {
                binding.rootContainer.viewTreeObserver.removeOnPreDrawListener(listener)
            }
            preDrawListener = null
        }
        modeSlideAnimator?.cancel()
        modeSlideAnimator = null
        statusPulseAnimator?.cancel()
        statusPulseAnimator = null
        binding.splashOverlay.release()
        mainHandler.removeCallbacksAndMessages(null)
        dbExecutor.shutdownNow()
        barcodeScanner.close()
        releaseMediaPlayer()
        binding.glSurfaceView.queueEvent {
            videoPlaneRenderer.release()
            liquidGlassBackdropRenderer.release()
        }
        synchronized(sessionLock) {
            session?.close()
            session = null
        }
    }

    // -------------------------------------------------------------------------
    // GLSurfaceView.Renderer
    // -------------------------------------------------------------------------

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        backgroundRenderer.createOnGlThread()
        liquidGlassBackdropRenderer.createOnGlThread()
        liveBackdropNotified = false
        val surface = videoPlaneRenderer.createOnGlThread()
        mainHandler.post {
            videoSurface = surface
            mediaPlayer?.setSurface(surface)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        displayRotationHelper.onSurfaceChanged(width, height)
        liquidGlassBackdropRenderer.onSurfaceChanged(width, height)
        val glassReady = liquidGlassBackdropRenderer.isReady
        if (glassReady != liveBackdropNotified) {
            liveBackdropNotified = glassReady
            mainHandler.post { applyLiveBackdropMode(glassReady) }
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        val currentSession: Session
        val frame = synchronized(sessionLock) {
            currentSession = session ?: return
            displayRotationHelper.updateSessionIfNeeded(currentSession)
            try {
                currentSession.setCameraTextureName(backgroundRenderer.textureId)
                currentSession.update()
            } catch (e: CameraNotAvailableException) {
                Log.e(TAG, "Camera not available during onDrawFrame", e)
                return
            } catch (e: Exception) {
                Log.e(TAG, "ARCore update failed", e)
                return
            }
        }

        backgroundRenderer.draw(frame)

        // Optional offline QR scanning directly from ARCore camera frame (no camera conflict).
        if (qrModeEnabled && databaseReady) {
            tryScanQrFromFrame(currentSession, frame)
        }

        val camera = frame.camera
        if (camera.trackingState != TrackingState.TRACKING || !databaseReady) {
            handleNoActiveTarget()
            liquidGlassBackdropRenderer.draw(backgroundRenderer)
            return
        }

        camera.getProjectionMatrix(projMatrix, 0, 0.05f, 20f)
        camera.getViewMatrix(viewMatrix, 0)
        android.opengl.Matrix.multiplyMM(viewProjMatrix, 0, projMatrix, 0, viewMatrix, 0)

        val updatedImages = frame.getUpdatedTrackables(AugmentedImage::class.java)
        val filterId = lockedExperienceId
        var activeImage: AugmentedImage? = null
        var activeExp: ArExperience? = null

        val match = findVisibleImage(updatedImages, filterId)
            ?: findVisibleImage(currentSession.getAllTrackables(AugmentedImage::class.java), filterId)

        if (match != null) {
            activeImage = match.first
            activeExp = match.second
        }

        // Full tracking only; reject LAST_KNOWN_POSE so playback stops when out of view.
        if (activeImage != null && activeExp != null) {
            activeImage.centerPose.toMatrix(poseMatrix, 0)
            if (isImageInViewport(poseMatrix, activeImage.extentX, activeImage.extentZ)) {
                logTrackingTransition(activeImage.name, "FULL_TRACKING (visible)")
                logEstimatedSizeIfChanged(camera, activeImage)
                clearEstimatingHint()
                currentlyTracking = true
                lastSeenMs = SystemClock.elapsedRealtime()
                pendingLostPause = false

                val targetExp = activeExp
                if (loadedExperienceId != targetExp.id || (!isPlayerPrepared && !isPlayerPreparing)) {
                    mainHandler.post { ensureExperiencePlaying(targetExp) }
                } else {
                    mainHandler.post { resumeIfAllowed(targetExp) }
                }

                videoPlaneRenderer.updateTextureIfNeeded()
                videoPlaneRenderer.draw(
                    viewMatrix = viewMatrix,
                    projMatrix = projMatrix,
                    poseMatrix = poseMatrix,
                    extentX = activeImage.extentX,
                    extentZ = activeImage.extentZ,
                    videoAspect = videoAspectRatio,
                    transparentSideBySide = targetExp.transparentSideBySide
                )
            } else {
                logTrackingTransition(activeImage.name, "OUT_OF_VIEW")
                handleNoActiveTarget()
            }
        } else {
            val pausedMatch = findPausedImage(updatedImages, filterId)
            if (pausedMatch != null) {
                val (pausedImage, pausedExp) = pausedMatch
                logTrackingTransition(pausedImage.name, "PAUSED (estimating size)")
                val now = SystemClock.elapsedRealtime()
                val shouldUpdateHint = !estimatingHintActive || estimatingTitle != pausedExp.title
                estimatingTitle = pausedExp.title
                estimatingUntilMs = now + ESTIMATING_HINT_MS
                estimatingHintActive = true
                mainHandler.post {
                    if (loadedExperienceId != pausedExp.id || (!isPlayerPrepared && !isPlayerPreparing)) {
                        ensureExperienceLoadedOnly(pausedExp)
                    }
                    if (shouldUpdateHint && !currentlyTracking && now > unknownQrBannerUntilMs) {
                        refreshHudForIdleState()
                    }
                }
            } else {
                val anyTracked = currentSession.getAllTrackables(AugmentedImage::class.java)
                    .firstOrNull { it.trackingState == TrackingState.TRACKING }
                if (anyTracked != null) {
                    logTrackingTransition(anyTracked.name, "${anyTracked.trackingMethod} (hidden)")
                } else {
                    logTrackingTransition("none", "IDLE")
                }
                if (estimatingHintActive && SystemClock.elapsedRealtime() >= estimatingUntilMs) {
                    clearEstimatingHint()
                    mainHandler.post {
                        if (!currentlyTracking && SystemClock.elapsedRealtime() > unknownQrBannerUntilMs) {
                            refreshHudForIdleState()
                        }
                    }
                }
            }
            handleNoActiveTarget()
        }

        liquidGlassBackdropRenderer.draw(backgroundRenderer)
    }

    private fun findPausedImage(
        images: Collection<AugmentedImage>,
        filterId: String?
    ): Pair<AugmentedImage, ArExperience>? {
        for (img in images) {
            if (img.trackingState != TrackingState.PAUSED) continue
            val exp = registry.findById(img.name) ?: continue
            if (filterId != null && exp.id != filterId) continue
            return img to exp
        }
        return null
    }

    private fun logEstimatedSizeIfChanged(
        camera: com.google.ar.core.Camera,
        image: AugmentedImage
    ) {
        val ex = image.extentX
        val ez = image.extentZ
        val sizeChanged = kotlin.math.abs(ex - lastLoggedExtentX) > 0.005f ||
            kotlin.math.abs(ez - lastLoggedExtentZ) > 0.005f
        if (!sizeChanged) return
        lastLoggedExtentX = ex
        lastLoggedExtentZ = ez
        val camPose = camera.pose
        val imgPose = image.centerPose
        val dx = camPose.tx() - imgPose.tx()
        val dy = camPose.ty() - imgPose.ty()
        val dz = camPose.tz() - imgPose.tz()
        val dist = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
        Log.i(
            TAG,
            java.lang.String.format(
                java.util.Locale.US,
                "Target [%s] size=%.3fx%.3fm dist=%.3fm",
                image.name,
                ex,
                ez,
                dist
            )
        )
    }

    private fun findVisibleImage(
        images: Collection<AugmentedImage>,
        filterId: String?
    ): Pair<AugmentedImage, ArExperience>? {
        for (img in images) {
            if (img.trackingState != TrackingState.TRACKING) continue
            // Reject LAST_KNOWN_POSE so videos hide immediately once the photo isn't seen.
            if (img.trackingMethod != AugmentedImage.TrackingMethod.FULL_TRACKING) continue
            val exp = registry.findById(img.name) ?: continue
            if (filterId != null && exp.id != filterId) continue
            return img to exp
        }
        return null
    }

    private fun isImageInViewport(
        poseMat: FloatArray,
        extentX: Float,
        extentZ: Float
    ): Boolean {
        if (extentX <= 0f || extentZ <= 0f) return false
        val hx = extentX * 0.5f
        val hz = extentZ * 0.5f
        // Check center + 4 corners in clip space; visible if any point is inside viewport bounds.
        val sampleX = floatArrayOf(0f, -hx, hx, -hx, hx)
        val sampleZ = floatArrayOf(0f, -hz, -hz, hz, hz)
        for (i in sampleX.indices) {
            cornerLocal[0] = sampleX[i]
            cornerLocal[1] = 0f
            cornerLocal[2] = sampleZ[i]
            cornerLocal[3] = 1f
            android.opengl.Matrix.multiplyMV(cornerWorld, 0, poseMat, 0, cornerLocal, 0)
            android.opengl.Matrix.multiplyMV(cornerClip, 0, viewProjMatrix, 0, cornerWorld, 0)
            val w = cornerClip[3]
            if (w <= 0.01f) continue
            val ndcX = cornerClip[0] / w
            val ndcY = cornerClip[1] / w
            if (ndcX in -1.05f..1.05f && ndcY in -1.05f..1.05f) {
                return true
            }
        }
        return false
    }

    private fun logTrackingTransition(name: String, state: String) {
        val key = "$name:$state"
        if (key != lastLoggedTrackingKey) {
            lastLoggedTrackingKey = key
            Log.i(TAG, "Tracking state [$name] -> $state")
        }
    }

    private fun tryScanQrFromFrame(currentSession: Session, frame: com.google.ar.core.Frame) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastQrScanMs < QR_SCAN_INTERVAL_MS) return
        if (!qrScanInFlight.compareAndSet(false, true)) return

        val mediaImage = try {
            frame.acquireCameraImage()
        } catch (_: NotYetAvailableException) {
            qrScanInFlight.set(false)
            return
        } catch (e: Exception) {
            Log.w(TAG, "acquireCameraImage failed", e)
            qrScanInFlight.set(false)
            return
        }

        lastQrScanMs = now
        val rotation = try {
            displayRotationHelper.getCameraSensorToDisplayRotation(currentSession.cameraConfig.cameraId)
        } catch (_: Exception) {
            90
        }

        val inputImage = try {
            InputImage.fromMediaImage(mediaImage, rotation)
        } catch (e: Exception) {
            mediaImage.close()
            qrScanInFlight.set(false)
            return
        }

        barcodeScanner.process(inputImage)
            .addOnSuccessListener { barcodes ->
                val raw = barcodes.firstNotNullOfOrNull { it.rawValue } ?: return@addOnSuccessListener
                val matched = registry.findByQrValue(raw)
                if (matched != null) {
                    if (lockedExperienceId != matched.id) {
                        Log.i(TAG, "QR matched offline experience: ${matched.id}")
                        lockedExperienceId = matched.id
                        unknownQrBannerUntilMs = 0L
                        mainHandler.post {
                            updateModeButtons()
                            setStatus(
                                getString(R.string.status_target_locked, matched.title),
                                R.color.status_qr
                            )
                            ensureExperienceLoadedOnly(matched)
                        }
                    }
                } else {
                    Log.i(TAG, "QR scanned but not in offline registry: $raw")
                    unknownQrBannerUntilMs = SystemClock.elapsedRealtime() + 2500L
                    mainHandler.post {
                        setStatus(getString(R.string.status_qr_unknown), R.color.status_warn)
                    }
                }
            }
            .addOnFailureListener { e ->
                Log.w(TAG, "Offline QR scan error", e)
            }
            .addOnCompleteListener {
                mediaImage.close()
                qrScanInFlight.set(false)
            }
    }

    private fun handleNoActiveTarget() {
        val now = SystemClock.elapsedRealtime()
        if (currentlyTracking && !pendingLostPause && now - lastSeenMs > TRACKING_LOSS_GRACE_MS) {
            currentlyTracking = false
            pendingLostPause = true
            mainHandler.post {
                mediaPlayer?.let { mp ->
                    if (isPlayerPrepared && mp.isPlaying) {
                        mp.pause()
                    }
                }
                updatePlaybackControlsUi()
                if (now > unknownQrBannerUntilMs) {
                    refreshHudForIdleState()
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // MediaPlayer management (main thread)
    // -------------------------------------------------------------------------

    private fun ensureExperienceLoadedOnly(exp: ArExperience) {
        if (loadedExperienceId == exp.id && (isPlayerPrepared || isPlayerPreparing)) return
        prepareExperience(exp, autoStart = false)
    }

    private fun ensureExperiencePlaying(exp: ArExperience) {
        if (!currentlyTracking) return
        if (loadedExperienceId == exp.id) {
            resumeIfAllowed(exp)
            return
        }
        userPaused = false
        prepareExperience(exp, autoStart = true)
    }

    private fun resumeIfAllowed(exp: ArExperience) {
        val mp = mediaPlayer ?: return
        if (!currentlyTracking || loadedExperienceId != exp.id || !isPlayerPrepared || userPaused) return
        if (!mp.isPlaying) {
            mp.start()
            updatePlaybackControlsUi()
        }
        binding.qrReticle.visibility = View.GONE
        setStatus(getString(R.string.status_tracking, exp.title), R.color.status_tracking)
    }

    private fun prepareExperience(exp: ArExperience, autoStart: Boolean) {
        val surface = videoSurface ?: return
        val mp = mediaPlayer ?: MediaPlayer().also { mediaPlayer = it }

        loadedExperienceId = exp.id
        isPlayerPrepared = false
        isPlayerPreparing = true
        binding.glSurfaceView.queueEvent { videoPlaneRenderer.resetFrameState() }

        try {
            mp.reset()
            mp.setSurface(surface)
            val afd = assets.openFd(exp.videoAsset)
            afd.use {
                mp.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
            mp.isLooping = exp.loop
            val vol = if (isMuted) 0f else 1f
            mp.setVolume(vol, vol)

            mp.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0) {
                    val effectiveW = if (exp.transparentSideBySide) w / 2f else w.toFloat()
                    videoAspectRatio = effectiveW / h.toFloat()
                }
            }
            mp.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "MediaPlayer error what=$what extra=$extra for ${exp.id}")
                isPlayerPrepared = false
                isPlayerPreparing = false
                setStatus("Video playback error ($what)", R.color.status_warn)
                true
            }
            mp.setOnPreparedListener { player ->
                if (loadedExperienceId != exp.id) return@setOnPreparedListener
                isPlayerPreparing = false
                isPlayerPrepared = true
                if (player.videoWidth > 0 && player.videoHeight > 0) {
                    val effectiveW =
                        if (exp.transparentSideBySide) player.videoWidth / 2f
                        else player.videoWidth.toFloat()
                    videoAspectRatio = effectiveW / player.videoHeight.toFloat()
                }
                if (autoStart && currentlyTracking && !userPaused) {
                    player.start()
                    binding.qrReticle.visibility = View.GONE
                    setStatus(getString(R.string.status_tracking, exp.title), R.color.status_tracking)
                }
                updatePlaybackControlsUi()
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            isPlayerPreparing = false
            isPlayerPrepared = false
            Log.e(TAG, "Failed preparing asset ${exp.videoAsset}", e)
            setStatus("Failed loading video: ${exp.videoAsset}", R.color.status_warn)
        }
    }

    private fun releaseMediaPlayer() {
        isPlayerPrepared = false
        isPlayerPreparing = false
        loadedExperienceId = null
        mediaPlayer?.release()
        mediaPlayer = null
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "ViAR"
        private const val QR_SCAN_INTERVAL_MS = 450L
        private const val TRACKING_LOSS_GRACE_MS = 120L
        private const val ESTIMATING_HINT_MS = 2000L
    }
}

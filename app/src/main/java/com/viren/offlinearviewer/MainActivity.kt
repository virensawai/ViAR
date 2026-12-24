package com.viren.offlinearviewer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import android.view.Surface
import android.view.View
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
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
import com.viren.offlinearviewer.gl.VideoPlaneRenderer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class MainActivity : AppCompatActivity(), GLSurfaceView.Renderer {

    private lateinit var binding: ActivityMainBinding
    private lateinit var registry: ExperienceRegistry
    private lateinit var displayRotationHelper: DisplayRotationHelper

    private val backgroundRenderer = BackgroundRenderer()
    private val videoPlaneRenderer = VideoPlaneRenderer()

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

    // Reusable GL matrices & frustum projection buffers
    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val viewProjMatrix = FloatArray(16)
    private val poseMatrix = FloatArray(16)
    private val cornerLocal = FloatArray(4)
    private val cornerWorld = FloatArray(4)
    private val cornerClip = FloatArray(4)
    private var lastLoggedTrackingKey = ""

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
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySystemBarInsets()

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
        updateModeButtons()
        updateAudioIcon()
    }

    private fun applySystemBarInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.topHud.setPadding(
                dp(16),
                bars.top + dp(12),
                dp(16),
                0
            )
            binding.bottomHud.translationY = -bars.bottom.toFloat()
            insets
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

        binding.btnModeAll.setOnClickListener {
            qrModeEnabled = false
            lockedExperienceId = null
            unknownQrBannerUntilMs = 0L
            updateModeButtons()
            refreshHudForIdleState()
        }

        binding.btnModeQr.setOnClickListener {
            qrModeEnabled = true
            updateModeButtons()
            refreshHudForIdleState()
        }

        binding.btnClearFilter.setOnClickListener {
            lockedExperienceId = null
            unknownQrBannerUntilMs = 0L
            updateModeButtons()
            refreshHudForIdleState()
        }

        binding.btnPlayPause.setOnClickListener {
            val mp = mediaPlayer ?: return@setOnClickListener
            if (!isPlayerPrepared) return@setOnClickListener
            if (mp.isPlaying) {
                userPaused = true
                mp.pause()
                binding.btnPlayPause.setImageResource(android.R.drawable.ic_media_play)
                loadedExperienceId?.let { id ->
                    val title = registry.findById(id)?.title ?: id
                    setStatus(getString(R.string.status_paused, title), R.color.status_warn)
                }
            } else {
                userPaused = false
                mp.start()
                binding.btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)
                loadedExperienceId?.let { id ->
                    val title = registry.findById(id)?.title ?: id
                    setStatus(getString(R.string.status_tracking, title), R.color.status_tracking)
                }
            }
        }

        binding.btnReplay.setOnClickListener {
            val mp = mediaPlayer ?: return@setOnClickListener
            if (!isPlayerPrepared) return@setOnClickListener
            userPaused = false
            mp.seekTo(0)
            if (!mp.isPlaying) mp.start()
            binding.btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)
        }

        binding.btnAudio.setOnClickListener {
            isMuted = !isMuted
            val vol = if (isMuted) 0f else 1f
            mediaPlayer?.setVolume(vol, vol)
            updateAudioIcon()
        }
    }

    private fun updateModeButtons() {
        if (qrModeEnabled) {
            binding.btnModeQr.setBackgroundResource(R.drawable.bg_pill_accent)
            binding.btnModeQr.setTextColor(ContextCompat.getColor(this, R.color.black))
            binding.btnModeAll.background = null
            binding.btnModeAll.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        } else {
            binding.btnModeAll.setBackgroundResource(R.drawable.bg_pill_accent)
            binding.btnModeAll.setTextColor(ContextCompat.getColor(this, R.color.black))
            binding.btnModeQr.background = null
            binding.btnModeQr.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }

        val locked = lockedExperienceId?.let { registry.findById(it) }
        if (locked != null) {
            binding.lockedChip.visibility = View.VISIBLE
            binding.lockedChipText.text = locked.title
        } else {
            binding.lockedChip.visibility = View.GONE
        }

        binding.qrReticle.visibility =
            if (qrModeEnabled && locked == null && !currentlyTracking) View.VISIBLE else View.GONE
    }

    private fun updateAudioIcon() {
        binding.btnAudio.setImageResource(
            if (isMuted) android.R.drawable.ic_lock_silent_mode
            else android.R.drawable.ic_lock_silent_mode_off
        )
    }

    private fun refreshHudForIdleState() {
        if (!databaseReady) {
            setStatus(getString(R.string.status_initializing), R.color.status_idle)
            return
        }
        val locked = lockedExperienceId?.let { registry.findById(it) }
        when {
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
        updateModeButtons()
    }

    private fun setStatus(message: String, colorRes: Int) {
        val key = "$message|$colorRes"
        if (key == lastUiStatusKey) return
        lastUiStatusKey = key
        binding.statusText.text = message
        val dot = binding.statusDot.background
        if (dot is GradientDrawable) {
            dot.setColor(ContextCompat.getColor(this, colorRes))
        }
    }

    private fun showMessage(text: String, showButton: Boolean) {
        binding.messageText.text = text
        binding.btnPermission.visibility = if (showButton) View.VISIBLE else View.GONE
        binding.messageOverlay.visibility = View.VISIBLE
    }

    override fun onResume() {
        super.onResume()
        if (!hasCameraPermission()) {
            if (!permissionPromptShown) {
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
            setStatus(getString(R.string.status_initializing), R.color.status_idle)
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

                        val index = db.addImage(exp.id, opaque, exp.physicalWidthMeters)
                        opaque.recycle()
                        loadedNames.add("${exp.id} (#$index)")
                        Log.i(TAG, "Registered AR target '${exp.id}' -> index $index (${exp.physicalWidthMeters}m)")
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
        lastLoggedTrackingKey = ""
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
        mainHandler.removeCallbacksAndMessages(null)
        dbExecutor.shutdownNow()
        barcodeScanner.close()
        releaseMediaPlayer()
        binding.glSurfaceView.queueEvent {
            videoPlaneRenderer.release()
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
        val surface = videoPlaneRenderer.createOnGlThread()
        mainHandler.post {
            videoSurface = surface
            mediaPlayer?.setSurface(surface)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        displayRotationHelper.onSurfaceChanged(width, height)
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

        // Strict visibility check: only FULL_TRACKING (actively seen in current frame)
        // and inside the camera viewport — never LAST_KNOWN_POSE — so the video never
        // keeps floating after the trigger image leaves the camera view.
        if (activeImage != null && activeExp != null) {
            activeImage.centerPose.toMatrix(poseMatrix, 0)
            if (isImageInViewport(poseMatrix, activeImage.extentX, activeImage.extentZ)) {
                logTrackingTransition(activeImage.name, "FULL_TRACKING (visible)")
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
            val anyTracked = currentSession.getAllTrackables(AugmentedImage::class.java)
                .firstOrNull { it.trackingState == TrackingState.TRACKING }
            if (anyTracked != null) {
                logTrackingTransition(anyTracked.name, "${anyTracked.trackingMethod} (hidden)")
            } else {
                logTrackingTransition("none", "IDLE")
            }
            handleNoActiveTarget()
        }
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
                binding.btnPlayPause.setImageResource(android.R.drawable.ic_media_play)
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
            binding.btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)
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
                    binding.btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)
                    binding.qrReticle.visibility = View.GONE
                    setStatus(getString(R.string.status_tracking, exp.title), R.color.status_tracking)
                }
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
    }
}

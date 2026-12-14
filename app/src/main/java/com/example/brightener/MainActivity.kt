package com.example.brightener

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.ResultReceiver
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingDumpRunnable: Runnable? = null

    private var contrast = 1.0f // pivots around 0.5 mid-gray (0.50 - 2.50)
    private var gain = 1.0f     // multiplies every channel (1.00 - 2.50)
    private var lift = 0.0f     // added to every channel (0.000 - 0.150), raises blacks
    private var overlayOpacity = OverlayService.DEFAULT_OPACITY
    private var lastFilteredDump = ""

    private lateinit var shizukuStatusText: TextView
    private lateinit var authorizeButton: Button
    private lateinit var status: TextView
    private lateinit var forceSdrSwitch: SwitchCompat
    private lateinit var nightReadingStatusText: TextView
    private lateinit var brightnessLabel: TextView
    private lateinit var brightnessBar: SeekBar
    private lateinit var overlaySwitch: SwitchCompat
    private lateinit var overlayOpacityLabel: TextView
    private lateinit var overlayOpacityBar: SeekBar
    private lateinit var sfNoteText: TextView
    private lateinit var contrastLabel: TextView
    private lateinit var gainLabel: TextView
    private lateinit var liftLabel: TextView
    private lateinit var contrastBar: SeekBar
    private lateinit var gainBar: SeekBar
    private lateinit var liftBar: SeekBar
    private lateinit var dumpOutputText: TextView

    private var updatingForceSdrSwitch = false
    private var updatingOverlaySwitch = false
    private var pendingStartOverlayAfterNotificationPermission = false

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE) {
                refreshShizukuState()
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    status.text = "Shizuku authorized."
                    syncCurrentDisplayState()
                } else {
                    status.text = "Shizuku permission denied."
                }
            }
        }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread {
            refreshShizukuState()
            syncCurrentDisplayState()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread {
            refreshShizukuState()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val dp = resources.displayMetrics.density
        val basePad = (18 * dp).toInt()
        val sectionGap = (16 * dp).toInt()
        val smallGap = (8 * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // --- Shizuku status & authorization ---
        shizukuStatusText = TextView(this).apply {
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
        }
        root.addView(shizukuStatusText)

        authorizeButton = Button(this).apply {
            text = "Authorize Shizuku"
            setOnClickListener {
                if (!Shizuku.pingBinder()) {
                    status.text = "Start Shizuku first, then tap Authorize Shizuku."
                } else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
                } else {
                    refreshShizukuState()
                    syncCurrentDisplayState()
                }
            }
        }
        root.addView(authorizeButton)

        status = TextView(this).apply {
            text = "Ready"
            textSize = 14f
            setPadding(0, smallGap, 0, sectionGap)
        }
        root.addView(status)

        // --- Non-root Shizuku controls (work on Pixel & Xiaomi Pad 7) ---
        root.addView(sectionHeader("Video Brightness (Shizuku)", dp))

        forceSdrSwitch = SwitchCompat(this).apply {
            text = "Force bright SDR (disable HDR10 / Dolby Vision / HLG)"
            setOnCheckedChangeListener { _, isChecked ->
                if (!updatingForceSdrSwitch) {
                    setForceSdr(isChecked)
                }
            }
        }
        root.addView(forceSdrSwitch)

        root.addView(TextView(this).apply {
            text = "Stops YouTube, Prime Video & Netflix from switching to dim HDR. Reopen or reload the video after toggling."
            textSize = 12f
            setPadding(0, 0, 0, smallGap)
        })

        nightReadingStatusText = TextView(this).apply {
            text = "Night Light / Reading Mode: checking..."
            textSize = 12f
        }
        root.addView(nightReadingStatusText)

        val nightReadingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, sectionGap)
        }
        nightReadingRow.addView(Button(this).apply {
            text = "Disable Night & Reading"
            setOnClickListener {
                disableNightLightAndReadingMode()
            }
        })
        nightReadingRow.addView(Button(this).apply {
            text = "Restore"
            setOnClickListener {
                restoreNightLightAndReadingMode()
            }
        })
        root.addView(nightReadingRow)

        brightnessLabel = TextView(this).apply {
            text = "Display brightness: 100%"
        }
        root.addView(brightnessLabel)

        brightnessBar = slider(max = 99, initial = 99) { p ->
            val pct = p + 1
            brightnessLabel.text = String.format(Locale.US, "Display brightness: %d%%", pct)
            applyBrightness(pct / 100f)
        }
        root.addView(brightnessBar)

        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, smallGap, 0, sectionGap)
        }
        quickRow.addView(Button(this).apply {
            text = "Max Brightness"
            setOnClickListener {
                brightnessBar.progress = 99
                brightnessLabel.text = "Display brightness: 100%"
                applyBrightness(1.0f)
            }
        })
        quickRow.addView(Button(this).apply {
            text = "Display Settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS))
            }
        })
        root.addView(quickRow)

        root.addView(TextView(this).apply {
            text = "Tip (Xiaomi Pad 7): In Display Settings -> Colour scheme -> Advanced settings, lowering Gamma and raising Contrast/Value applies in display hardware across Netflix, Prime & YouTube."
            textSize = 12f
            setPadding(0, 0, 0, sectionGap)
        })

        // --- Overlay black lift (no root) ---
        root.addView(sectionHeader("Overlay black lift (no root)", dp))

        overlaySwitch = SwitchCompat(this).apply {
            text = "Enable white black-lift overlay"
            setOnCheckedChangeListener { _, isChecked ->
                if (!updatingOverlaySwitch) {
                    if (isChecked) {
                        requestStartOverlay()
                    } else {
                        stopOverlayService()
                    }
                }
            }
        }
        root.addView(overlaySwitch)

        overlayOpacityLabel = TextView(this).apply {
            setPadding(0, smallGap, 0, 0)
        }
        root.addView(overlayOpacityLabel)

        val initialOverlayPct = (OverlayService.loadSavedOpacity(this) * 100f).toInt().coerceIn(0, 50)
        overlayOpacity = initialOverlayPct / 100f
        updateOverlayOpacityLabel(initialOverlayPct)

        overlayOpacityBar = slider(max = 50, initial = initialOverlayPct) { pct ->
            overlayOpacity = pct / 100f
            OverlayService.saveOpacity(this, overlayOpacity)
            updateOverlayOpacityLabel(pct)
            if (OverlayService.isRunning) {
                updateRunningOverlayOpacity(overlayOpacity)
            }
        }
        root.addView(overlayOpacityBar)

        root.addView(TextView(this).apply {
            text = "Draws a touch-through translucent white overlay to lift dark scenes without root."
            textSize = 12f
            setPadding(0, 0, 0, sectionGap)
        })

        // --- SurfaceFlinger Color Matrix (Root only on Android 16/17) ---
        root.addView(sectionHeader("SurfaceFlinger Color Matrix (Root Only)", dp))

        sfNoteText = TextView(this).apply {
            textSize = 12f
            setPadding(0, 0, 0, smallGap)
        }
        root.addView(sfNoteText)

        contrastLabel = TextView(this)
        root.addView(contrastLabel)
        contrastBar = slider(max = 200, initial = 50) { p ->
            contrast = 0.5f + p / 100f
            updateMatrixLabels()
            applyColorMatrix()
        }
        root.addView(contrastBar)

        gainLabel = TextView(this).apply { setPadding(0, smallGap, 0, 0) }
        root.addView(gainLabel)
        gainBar = slider(max = 150, initial = 0) { p ->
            gain = 1f + p / 100f
            updateMatrixLabels()
            applyColorMatrix()
        }
        root.addView(gainBar)

        liftLabel = TextView(this).apply { setPadding(0, smallGap, 0, 0) }
        root.addView(liftLabel)
        liftBar = slider(max = 150, initial = 0) { p ->
            lift = p / 1000f
            updateMatrixLabels()
            applyColorMatrix()
        }
        root.addView(liftBar)

        val resetButton = Button(this).apply {
            text = "Reset Color Matrix"
            setOnClickListener {
                contrast = 1.0f
                gain = 1.0f
                lift = 0.0f
                contrastBar.progress = 50
                gainBar.progress = 0
                liftBar.progress = 0
                updateMatrixLabels()
                sendColorMatrix(null)
            }
        }
        root.addView(LinearLayout(this).apply {
            setPadding(0, smallGap, 0, sectionGap)
            addView(resetButton)
        })

        // --- Diagnostics ---
        root.addView(sectionHeader("Diagnostics", dp))

        val diagButtonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, smallGap)
        }
        diagButtonRow.addView(Button(this).apply {
            text = "Dump SurfaceFlinger in 10 s"
            setOnClickListener {
                scheduleSurfaceFlingerDump()
            }
        })
        diagButtonRow.addView(Button(this).apply {
            text = "Copy filtered text"
            setOnClickListener {
                copyFilteredDumpToClipboard()
            }
        })
        root.addView(diagButtonRow)

        dumpOutputText = TextView(this).apply {
            text = "Filtered SurfaceFlinger dump will appear here."
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            val pad = (8 * dp).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val dumpScrollView = object : ScrollView(this) {
            override fun onTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                        parent?.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        parent?.requestDisallowInterceptTouchEvent(false)
                }
                return super.onTouchEvent(ev)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (260 * dp).toInt()
            )
            setBackgroundColor(0x14808080)
            addView(dumpOutputText)
        }
        root.addView(dumpScrollView)

        updateMatrixLabels()

        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)

        refreshShizukuState()
        syncCurrentDisplayState()
        syncOverlayUiState()

        val scrollView = ScrollView(this).apply {
            clipToPadding = false
            setPadding(basePad, basePad, basePad, basePad)
            addView(root)
        }

        ViewCompat.setOnApplyWindowInsetsListener(scrollView) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(
                basePad + bars.left,
                basePad + bars.top,
                basePad + bars.right,
                basePad + bars.bottom
            )
            insets
        }

        setContentView(scrollView)
    }

    override fun onResume() {
        super.onResume()
        refreshShizukuState()
        syncCurrentDisplayState()
        syncOverlayUiState()
        syncSavedDumpUiState()
    }

    override fun onDestroy() {
        pendingDumpRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingDumpRunnable = null
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST_CODE &&
            pendingStartOverlayAfterNotificationPermission
        ) {
            pendingStartOverlayAfterNotificationPermission = false
            if (Settings.canDrawOverlays(this)) {
                startOverlayService()
            } else {
                setOverlaySwitchChecked(false)
                status.text = "Overlay permission is required before starting black-lift overlay."
            }
        }
    }

    private fun sectionHeader(title: String, dp: Float): TextView = TextView(this).apply {
        text = title
        textSize = 15f
        setTypeface(null, Typeface.BOLD)
        setPadding(0, (4 * dp).toInt(), 0, (6 * dp).toInt())
    }

    private fun refreshShizukuState() {
        val running = Shizuku.pingBinder()
        if (!running) {
            shizukuStatusText.text = "Shizuku: Not running"
            authorizeButton.visibility = View.VISIBLE
            sfNoteText.text = "Requires Shizuku running with Root (UID 0). Non-root Android denies SurfaceFlinger 1015."
            return
        }
        val granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            shizukuStatusText.text = "Shizuku: Running (permission needed)"
            authorizeButton.visibility = View.VISIBLE
            sfNoteText.text = "Authorize Shizuku first. Note: SurfaceFlinger 1015 only works if Shizuku runs as Root (UID 0)."
            return
        }
        val uid = runCatching { Shizuku.getUid() }.getOrDefault(-1)
        val mode = if (uid == 0) "Root (UID 0)" else "Shell (UID $uid, non-root)"
        shizukuStatusText.text = "Shizuku: Authorized - $mode"
        authorizeButton.visibility = View.GONE
        sfNoteText.text = if (uid == 0) {
            "Root detected: SurfaceFlinger color matrix sliders are supported."
        } else {
            "Unavailable without Root: Android blocks SurfaceFlinger 1015 from Shell (UID $uid). Use the Video Brightness controls above instead."
        }
    }

    private fun syncCurrentDisplayState() {
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            return
        }
        runServiceShellCommandAsync("display", "get-user-disabled-hdr-types") { result ->
            result.onSuccess { out ->
                val hdrDisabled = out.contains("1") && out.contains("2")
                updatingForceSdrSwitch = true
                forceSdrSwitch.isChecked = hdrDisabled
                updatingForceSdrSwitch = false
            }
        }
        refreshNightReadingStatusAsync()
    }

    private fun refreshNightReadingStatusAsync() {
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            return
        }
        ioExecutor.execute {
            val nightAct = readSettingBlocking("secure", "night_display_activated")
            val nightAuto = readSettingBlocking("secure", "night_display_auto_mode")
            val paperMode = readSettingBlocking("system", "screen_paper_mode_enabled")
            val hasSnapshot = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getBoolean(KEY_NIGHT_READING_SAVED, false)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val nightText = if (nightAct == "1") "ON" else "off"
                val autoText = when (nightAuto) {
                    "1" -> "custom schedule"
                    "2" -> "sunset-sunrise"
                    else -> "off"
                }
                val paperText = if (paperMode == "1") "ON" else "off"
                val savedNote = if (hasSnapshot) " (backup saved)" else ""
                nightReadingStatusText.text =
                    "Night Light: $nightText (auto: $autoText) | Reading Mode: $paperText$savedNote"
            }
        }
    }

    private fun disableNightLightAndReadingMode() {
        if (!Shizuku.pingBinder()) {
            status.text = "Shizuku is not running"
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
            status.text = "Grant Shizuku permission, then try again"
            return
        }
        ioExecutor.execute {
            val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            if (!prefs.getBoolean(KEY_NIGHT_READING_SAVED, false)) {
                val origNightAct = readSettingBlocking("secure", "night_display_activated")
                val origNightAuto = readSettingBlocking("secure", "night_display_auto_mode")
                val origPaper = readSettingBlocking("system", "screen_paper_mode_enabled")
                prefs.edit()
                    .putBoolean(KEY_NIGHT_READING_SAVED, true)
                    .putString(KEY_ORIG_NIGHT_ACTIVATED, origNightAct)
                    .putString(KEY_ORIG_NIGHT_AUTO_MODE, origNightAuto)
                    .putString(KEY_ORIG_PAPER_MODE, origPaper)
                    .apply()
            }

            val r1 = runServiceShellCommandBlocking(
                "settings",
                arrayOf("put", "secure", "night_display_activated", "0")
            )
            val r2 = runServiceShellCommandBlocking(
                "settings",
                arrayOf("put", "secure", "night_display_auto_mode", "0")
            )
            val r3 = runServiceShellCommandBlocking(
                "settings",
                arrayOf("put", "system", "screen_paper_mode_enabled", "0")
            )

            val firstFailure = listOf(r1, r2, r3).firstOrNull { it.isFailure }?.exceptionOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                status.text = if (firstFailure == null) {
                    "Night Light & Reading Mode disabled (previous state saved for Restore)."
                } else {
                    "Disable Night/Reading error: ${firstFailure.message}"
                }
                refreshNightReadingStatusAsync()
            }
        }
    }

    private fun restoreNightLightAndReadingMode() {
        if (!Shizuku.pingBinder()) {
            status.text = "Shizuku is not running"
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
            status.text = "Grant Shizuku permission, then try again"
            return
        }
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_NIGHT_READING_SAVED, false)) {
            status.text = "No saved Night Light / Reading Mode state to restore yet."
            return
        }
        val origNightAct = prefs.getString(KEY_ORIG_NIGHT_ACTIVATED, null)
        val origNightAuto = prefs.getString(KEY_ORIG_NIGHT_AUTO_MODE, null)
        val origPaper = prefs.getString(KEY_ORIG_PAPER_MODE, null)

        ioExecutor.execute {
            val r1 = restoreSettingBlocking("secure", "night_display_auto_mode", origNightAuto)
            val r2 = restoreSettingBlocking("secure", "night_display_activated", origNightAct)
            val r3 = restoreSettingBlocking("system", "screen_paper_mode_enabled", origPaper)
            val firstFailure = listOf(r1, r2, r3).firstOrNull { it.isFailure }?.exceptionOrNull()
            if (firstFailure == null) {
                prefs.edit().putBoolean(KEY_NIGHT_READING_SAVED, false).apply()
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                status.text = if (firstFailure == null) {
                    "Restored previous Night Light & Reading Mode settings."
                } else {
                    "Restore Night/Reading error: ${firstFailure.message}"
                }
                refreshNightReadingStatusAsync()
            }
        }
    }

    private fun readSettingBlocking(namespace: String, key: String): String? {
        val raw = runServiceShellCommandBlocking("settings", arrayOf("get", namespace, key))
            .getOrNull()
            ?.trim()
        return if (raw.isNullOrEmpty() || raw == "null") null else raw
    }

    private fun restoreSettingBlocking(namespace: String, key: String, value: String?): Result<String> {
        val args = if (value == null) {
            arrayOf("delete", namespace, key)
        } else {
            arrayOf("put", namespace, key, value)
        }
        return runServiceShellCommandBlocking("settings", args)
    }

    private fun setForceSdr(disableHdr: Boolean) {
        val args = if (disableHdr) {
            arrayOf("set-user-disabled-hdr-types", "1", "2", "3", "4")
        } else {
            arrayOf("set-user-disabled-hdr-types")
        }
        runServiceShellCommandAsync("display", *args) { result ->
            result
                .onSuccess {
                    status.text = if (disableHdr) {
                        "HDR disabled (Forced SDR). Reopen/reload video to apply."
                    } else {
                        "HDR re-enabled (default)."
                    }
                }
                .onFailure { e ->
                    status.text = "HDR toggle failed: ${e.message}"
                    updatingForceSdrSwitch = true
                    forceSdrSwitch.isChecked = !disableHdr
                    updatingForceSdrSwitch = false
                }
        }
    }

    private fun applyBrightness(level: Float) {
        val clamped = level.coerceIn(0.01f, 1.0f)
        val valueStr = String.format(Locale.US, "%.2f", clamped)
        runServiceShellCommandAsync("display", "set-brightness", valueStr) { result ->
            result
                .onSuccess {
                    status.text = String.format(Locale.US, "Brightness set to %d%%", (clamped * 100).toInt())
                }
                .onFailure { e ->
                    status.text = "Brightness failed: ${e.message}"
                }
        }
    }

    private fun updateMatrixLabels() {
        contrastLabel.text = String.format(
            Locale.US,
            "Contrast: %.2fx (deepens blacks & boosts highlights)",
            contrast
        )
        gainLabel.text = String.format(
            Locale.US,
            "Gain: %.2fx (brightens everything, clips highlights)",
            gain
        )
        liftLabel.text = String.format(
            Locale.US,
            "Shadow lift: +%.3f (raises blacks, greyer look)",
            lift
        )
    }

    private fun slider(max: Int, initial: Int, onChange: (Int) -> Unit) = SeekBar(this).apply {
        this.max = max
        this.progress = initial
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) onChange(p)
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
    }

    private fun applyColorMatrix() {
        val scale = gain * contrast
        val offset = 0.5f * (1f - contrast) + lift
        sendColorMatrix(
            floatArrayOf(
                scale, 0f, 0f, 0f,
                0f, scale, 0f, 0f,
                0f, 0f, scale, 0f,
                offset, offset, offset, 1f
            )
        )
    }

    private fun sendColorMatrix(m: FloatArray?) {
        if (!Shizuku.pingBinder()) {
            status.text = "Shizuku is not running"
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
            status.text = "Grant Shizuku permission, then try again"
            return
        }
        val sfBinder = SystemServiceHelper.getSystemService("SurfaceFlinger")
        if (sfBinder == null) {
            status.text = "SurfaceFlinger service not found"
            return
        }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken("android.ui.ISurfaceComposer")
            if (m == null) {
                data.writeInt(0)
            } else {
                data.writeInt(1)
                m.forEach { data.writeFloat(it) }
            }
            val ok = ShizukuBinderWrapper(sfBinder).transact(1015, data, reply, 0)
            if (!ok) {
                status.text = "SurfaceFlinger denied call (requires Root; non-root Shizuku UID ${Shizuku.getUid()} is blocked)"
                return
            }
            reply.readException()
            status.text = if (m == null) {
                "Reset color matrix to default"
            } else {
                String.format(
                    Locale.US,
                    "Applied: contrast=%.2fx gain=%.2fx lift=%.3f",
                    contrast,
                    gain,
                    lift
                )
            }
        } catch (e: Exception) {
            status.text = "SurfaceFlinger failed: ${e.javaClass.simpleName}: ${e.message}"
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun runServiceShellCommandAsync(
        serviceName: String,
        vararg args: String,
        onResult: (Result<String>) -> Unit
    ) {
        if (!Shizuku.pingBinder()) {
            onResult(Result.failure(IllegalStateException("Shizuku is not running")))
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
            onResult(Result.failure(SecurityException("Grant Shizuku permission, then try again")))
            return
        }
        val argList = Array(args.size) { args[it] }
        ioExecutor.execute {
            val result = runServiceShellCommandBlocking(serviceName, argList)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    onResult(result)
                }
            }
        }
    }

    private fun runServiceShellCommandBlocking(serviceName: String, args: Array<String>): Result<String> {
        val binder = SystemServiceHelper.getSystemService(serviceName)
            ?: return Result.failure(IllegalStateException("Service '$serviceName' not found"))

        val outFile = File.createTempFile("shizuku_out_", ".txt", cacheDir)
        val errFile = File.createTempFile("shizuku_err_", ".txt", cacheDir)
        var devNull: ParcelFileDescriptor? = null
        var outFd: ParcelFileDescriptor? = null
        var errFd: ParcelFileDescriptor? = null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            devNull = ParcelFileDescriptor.open(File("/dev/null"), ParcelFileDescriptor.MODE_READ_ONLY)
            outFd = ParcelFileDescriptor.open(
                outFile,
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
            )
            errFd = ParcelFileDescriptor.open(
                errFile,
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
            )

            data.writeFileDescriptor(devNull.fileDescriptor)
            data.writeFileDescriptor(outFd.fileDescriptor)
            data.writeFileDescriptor(errFd.fileDescriptor)
            data.writeStringArray(args)
            data.writeStrongBinder(null)
            ResultReceiver(null).writeToParcel(data, 0)

            val ok = ShizukuBinderWrapper(binder).transact(
                SHELL_COMMAND_TRANSACTION,
                data,
                reply,
                0
            )
            reply.readException()
            if (!ok) {
                return Result.failure(IllegalStateException("Service '$serviceName' refused shell command"))
            }
            val stdout = outFile.readText().trim()
            val stderr = errFile.readText().trim()
            return if (stderr.isNotEmpty() && stdout.isEmpty()) {
                Result.failure(IllegalStateException(stderr))
            } else {
                Result.success(if (stderr.isNotEmpty()) "$stdout\n$stderr" else stdout)
            }
        } catch (e: Exception) {
            return Result.failure(e)
        } finally {
            data.recycle()
            reply.recycle()
            runCatching { devNull?.close() }
            runCatching { outFd?.close() }
            runCatching { errFd?.close() }
            runCatching { outFile.delete() }
            runCatching { errFile.delete() }
        }
    }

    private fun syncOverlayUiState() {
        setOverlaySwitchChecked(OverlayService.isRunning)
        val pct = (OverlayService.loadSavedOpacity(this) * 100f).toInt().coerceIn(0, 50)
        overlayOpacity = pct / 100f
        overlayOpacityBar.progress = pct
        updateOverlayOpacityLabel(pct)
    }

    private fun setOverlaySwitchChecked(checked: Boolean) {
        updatingOverlaySwitch = true
        overlaySwitch.isChecked = checked
        updatingOverlaySwitch = false
    }

    private fun updateOverlayOpacityLabel(percent: Int) {
        overlayOpacityLabel.text = String.format(Locale.US, "Overlay opacity: %d%%", percent)
    }

    private fun requestStartOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            setOverlaySwitchChecked(false)
            status.text = "Grant 'Display over other apps' permission, then toggle overlay on again."
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingStartOverlayAfterNotificationPermission = true
            status.text = "Requesting notification permission for overlay service..."
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                NOTIFICATION_PERMISSION_REQUEST_CODE
            )
            return
        }

        startOverlayService()
    }

    private fun startOverlayService() {
        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_START
            putExtra(OverlayService.EXTRA_OPACITY, overlayOpacity)
        }
        ContextCompat.startForegroundService(this, intent)
        setOverlaySwitchChecked(true)
        status.text = String.format(
            Locale.US,
            "Black-lift overlay started (%d%% opacity).",
            (overlayOpacity * 100f).toInt()
        )
    }

    private fun stopOverlayService() {
        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_STOP
        }
        if (OverlayService.isRunning) {
            startService(intent)
        } else {
            stopService(intent)
        }
        setOverlaySwitchChecked(false)
        status.text = "Black-lift overlay stopped."
    }

    private fun updateRunningOverlayOpacity(opacity: Float) {
        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_SET_OPACITY
            putExtra(OverlayService.EXTRA_OPACITY, opacity)
        }
        startService(intent)
        status.text = String.format(
            Locale.US,
            "Black-lift overlay opacity: %d%%",
            (opacity * 100f).toInt()
        )
    }

    private fun syncSavedDumpUiState() {
        val savedFiltered = cachedFilteredDump
        if (savedFiltered.isNotEmpty() && lastFilteredDump != savedFiltered) {
            lastFilteredDump = savedFiltered
            dumpOutputText.text = savedFiltered
        }
        val savedStatus = cachedDumpStatus
        if (savedStatus != null && pendingDumpRunnable == null) {
            status.text = savedStatus
        }
    }

    private fun scheduleSurfaceFlingerDump() {
        if (!Shizuku.pingBinder()) {
            status.text = "Shizuku is not running"
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
            status.text = "Grant Shizuku permission, then try again"
            return
        }

        pendingDumpRunnable?.let { mainHandler.removeCallbacks(it) }
        cachedDumpStatus = null
        status.text = "Switch to Prime Video and play the video now..."

        // Keep process in foreground so HyperOS does not freeze the 10 s timer when Prime Video is fullscreen.
        val keepAliveIntent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_KEEP_ALIVE_FOR_DUMP
            putExtra(OverlayService.EXTRA_KEEP_ALIVE_MS, SF_DUMP_DELAY_MS + 10_000L)
        }
        runCatching { ContextCompat.startForegroundService(this, keepAliveIntent) }

        val task = Runnable {
            pendingDumpRunnable = null
            runSurfaceFlingerDumpAsync()
        }
        pendingDumpRunnable = task
        mainHandler.postDelayed(task, SF_DUMP_DELAY_MS)
    }

    private fun stopDumpKeepAlive() {
        if (!OverlayService.isRunning) {
            val stopIntent = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_STOP_KEEP_ALIVE
            }
            runCatching { startService(stopIntent) }
        }
    }

    private fun runSurfaceFlingerDumpAsync() {
        if (!Shizuku.pingBinder()) {
            stopDumpKeepAlive()
            val msg = "Dump failed: Shizuku is not running"
            cachedDumpStatus = msg
            status.text = msg
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            stopDumpKeepAlive()
            val msg = "Dump failed: Shizuku permission not granted"
            cachedDumpStatus = msg
            status.text = msg
            return
        }

        ioExecutor.execute {
            val result = performSurfaceFlingerDumpBlocking()
            runOnUiThread {
                stopDumpKeepAlive()
                result
                    .onSuccess { dumpResult ->
                        cachedFilteredDump = dumpResult.filteredText
                        val doneMsg = String.format(
                            Locale.US,
                            "Dump saved (%s): %d/%d lines -> %s",
                            dumpResult.method,
                            dumpResult.filteredLineCount,
                            dumpResult.totalLines,
                            dumpResult.savedPath
                        )
                        cachedDumpStatus = doneMsg
                        if (!isFinishing && !isDestroyed) {
                            lastFilteredDump = dumpResult.filteredText
                            dumpOutputText.text = dumpResult.filteredText.ifEmpty {
                                "(No matching lines found in ${dumpResult.totalLines} total lines)"
                            }
                            status.text = doneMsg
                        }
                    }
                    .onFailure { e ->
                        val errMsg = "SurfaceFlinger dump failed: ${e.javaClass.simpleName}: ${e.message}"
                        cachedDumpStatus = errMsg
                        if (!isFinishing && !isDestroyed) {
                            status.text = errMsg
                        }
                    }
            }
        }
    }

    private data class DumpResult(
        val savedPath: String,
        val totalLines: Int,
        val filteredLineCount: Int,
        val filteredText: String,
        val method: String
    )

    private fun performSurfaceFlingerDumpBlocking(): Result<DumpResult> {
        val sfBinder = SystemServiceHelper.getSystemService("SurfaceFlinger")
            ?: return Result.failure(IllegalStateException("SurfaceFlinger service not found"))

        val wrapped = ShizukuBinderWrapper(sfBinder)
        val tmpFile = File.createTempFile("sf_dump_", ".txt", cacheDir)
        var methodUsed = "DUMP_TRANSACTION"
        var transactError: Throwable? = null

        try {
            // ShizukuBinderWrapper only routes transact() through Shizuku (UID 2000);
            // binder.dump() bypasses Shizuku and runs as our app UID (causing Permission Denial).
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                ParcelFileDescriptor.open(
                    tmpFile,
                    ParcelFileDescriptor.MODE_CREATE or
                        ParcelFileDescriptor.MODE_READ_WRITE or
                        ParcelFileDescriptor.MODE_TRUNCATE
                ).use { pfd ->
                    data.writeFileDescriptor(pfd.fileDescriptor)
                    data.writeStringArray(arrayOf())
                    val ok = wrapped.transact(IBinder.DUMP_TRANSACTION, data, reply, 0)
                    if (reply.dataSize() > 0) {
                        reply.readException()
                    }
                    if (!ok) {
                        transactError = IllegalStateException("SurfaceFlinger DUMP_TRANSACTION returned false")
                    }
                }
            } catch (t: Throwable) {
                transactError = t
            } finally {
                data.recycle()
                reply.recycle()
            }

            // Fallback to binder.dump() if manual DUMP_TRANSACTION produced nothing
            if (transactError != null || tmpFile.length() == 0L) {
                methodUsed = "binder.dump"
                try {
                    ParcelFileDescriptor.open(
                        tmpFile,
                        ParcelFileDescriptor.MODE_CREATE or
                            ParcelFileDescriptor.MODE_READ_WRITE or
                            ParcelFileDescriptor.MODE_TRUNCATE
                    ).use { pfd ->
                        wrapped.dump(pfd.fileDescriptor, arrayOf())
                    }
                } catch (fallbackError: Throwable) {
                    transactError?.let { fallbackError.addSuppressed(it) }
                    return Result.failure(fallbackError)
                }
            }

            val fullDump = tmpFile.readText()
            if (fullDump.isEmpty()) {
                return Result.failure(
                    transactError ?: IllegalStateException("SurfaceFlinger dump returned empty output")
                )
            }
            if (fullDump.trimStart().startsWith("Permission Denial:", ignoreCase = true)) {
                return Result.failure(SecurityException(fullDump.trim()))
            }

            val outDir = getExternalFilesDir(null) ?: filesDir
            val outFile = File(outDir, "sf_dump.txt")
            outFile.writeText(fullDump)

            val allLines = fullDump.lineSequence().toList()
            val filteredLines = allLines
                .asSequence()
                .filter { isInterestingSurfaceFlingerLine(it) }
                .take(MAX_FILTERED_DUMP_LINES)
                .toList()

            return Result.success(
                DumpResult(
                    savedPath = outFile.absolutePath,
                    totalLines = allLines.size,
                    filteredLineCount = filteredLines.size,
                    filteredText = filteredLines.joinToString("\n"),
                    method = methodUsed
                )
            )
        } catch (e: Exception) {
            return Result.failure(e)
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    private fun isInterestingSurfaceFlingerLine(line: String): Boolean {
        val trimmed = line.trimStart()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("Layer [") ||
            trimmed.startsWith("Layer (") ||
            trimmed.startsWith("+ ") ||
            trimmed.startsWith("* ") ||
            trimmed.startsWith("name=", ignoreCase = true) ||
            trimmed.startsWith("Layer name", ignoreCase = true)
        ) {
            return true
        }
        return SF_FILTER_KEYWORDS.any { keyword -> line.contains(keyword, ignoreCase = true) }
    }

    private fun copyFilteredDumpToClipboard() {
        if (lastFilteredDump.isEmpty()) {
            status.text = "No filtered SurfaceFlinger dump to copy yet."
            return
        }
        val clipboard = getSystemService(ClipboardManager::class.java)
        if (clipboard == null) {
            status.text = "Clipboard service unavailable."
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("SurfaceFlinger dump", lastFilteredDump))
        status.text = "Copied filtered SurfaceFlinger dump to clipboard."
    }

    companion object {
        @Volatile
        private var cachedFilteredDump: String = ""

        @Volatile
        private var cachedDumpStatus: String? = null

        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 1
        private const val NOTIFICATION_PERMISSION_REQUEST_CODE = 2
        private const val PREFS_NAME = "brightener_prefs"
        private const val KEY_NIGHT_READING_SAVED = "night_reading_saved"
        private const val KEY_ORIG_NIGHT_ACTIVATED = "orig_night_activated"
        private const val KEY_ORIG_NIGHT_AUTO_MODE = "orig_night_auto_mode"
        private const val KEY_ORIG_PAPER_MODE = "orig_paper_mode"
        private const val SF_DUMP_DELAY_MS = 10_000L
        private const val MAX_FILTERED_DUMP_LINES = 400
        private val SF_FILTER_KEYWORDS = arrayOf(
            "com.amazon",
            "avod",
            "dataspace",
            "composition",
            "DEVICE",
            "CLIENT",
            "isSecure",
            "protected",
            "colorTransform",
            "hwc",
            "SurfaceView"
        )
        private const val SHELL_COMMAND_TRANSACTION =
            ('_'.code shl 24) or ('C'.code shl 16) or ('M'.code shl 8) or 'D'.code
    }
}

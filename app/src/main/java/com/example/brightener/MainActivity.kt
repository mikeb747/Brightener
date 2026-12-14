package com.example.brightener

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.ResultReceiver
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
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
    private var contrast = 1.0f // pivots around 0.5 mid-gray (0.50 - 2.50)
    private var gain = 1.0f     // multiplies every channel (1.00 - 2.50)
    private var lift = 0.0f     // added to every channel (0.000 - 0.150), raises blacks

    private lateinit var shizukuStatusText: TextView
    private lateinit var authorizeButton: Button
    private lateinit var status: TextView
    private lateinit var forceSdrSwitch: SwitchCompat
    private lateinit var brightnessLabel: TextView
    private lateinit var brightnessBar: SeekBar
    private lateinit var sfNoteText: TextView
    private lateinit var contrastLabel: TextView
    private lateinit var gainLabel: TextView
    private lateinit var liftLabel: TextView
    private lateinit var contrastBar: SeekBar
    private lateinit var gainBar: SeekBar
    private lateinit var liftBar: SeekBar

    private var updatingForceSdrSwitch = false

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
            setPadding(0, 0, 0, sectionGap)
        })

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
            setPadding(0, smallGap, 0, 0)
            addView(resetButton)
        })

        updateMatrixLabels()

        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)

        refreshShizukuState()
        syncCurrentDisplayState()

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
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        ioExecutor.shutdownNow()
        super.onDestroy()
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

    companion object {
        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 1
        private const val SHELL_COMMAND_TRANSACTION =
            ('_'.code shl 24) or ('C'.code shl 16) or ('M'.code shl 8) or 'D'.code
    }
}

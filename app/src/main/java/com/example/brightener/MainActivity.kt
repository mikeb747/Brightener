package com.example.brightener

import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Parcel
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private var contrast = 1.0f // pivots around 0.5 mid-gray (0.50 - 2.50)
    private var gain = 1.0f     // multiplies every channel (1.00 - 2.50)
    private var lift = 0.0f     // added to every channel (0.000 - 0.150), raises blacks

    private lateinit var status: TextView
    private lateinit var contrastLabel: TextView
    private lateinit var gainLabel: TextView
    private lateinit var liftLabel: TextView
    private lateinit var contrastBar: SeekBar
    private lateinit var gainBar: SeekBar
    private lateinit var liftBar: SeekBar

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE) {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    if (contrast == 1.0f && gain == 1.0f && lift == 0.0f) {
                        status.text = "Shizuku permission granted. Ready."
                    } else {
                        apply()
                    }
                } else {
                    status.text = "Shizuku permission denied"
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)

        val dp = resources.displayMetrics.density
        val basePad = (20 * dp).toInt()
        val sectionGap = (16 * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        status = TextView(this).apply {
            text = if (Shizuku.pingBinder()) "Ready" else "Ready (start Shizuku first)"
            textSize = 15f
            setPadding(0, 0, 0, sectionGap)
        }
        root.addView(status)

        contrastLabel = TextView(this)
        root.addView(contrastLabel)
        contrastBar = slider(max = 200, initial = 50) { p ->
            contrast = 0.5f + p / 100f
            updateLabels()
            apply()
        }
        root.addView(contrastBar)

        gainLabel = TextView(this).apply { setPadding(0, sectionGap, 0, 0) }
        root.addView(gainLabel)
        gainBar = slider(max = 150, initial = 0) { p ->
            gain = 1f + p / 100f
            updateLabels()
            apply()
        }
        root.addView(gainBar)

        liftLabel = TextView(this).apply { setPadding(0, sectionGap, 0, 0) }
        root.addView(liftLabel)
        liftBar = slider(max = 150, initial = 0) { p ->
            lift = p / 1000f
            updateLabels()
            apply()
        }
        root.addView(liftBar)

        val resetButton = Button(this).apply {
            text = "Reset"
            setOnClickListener {
                contrast = 1.0f
                gain = 1.0f
                lift = 0.0f
                contrastBar.progress = 50
                gainBar.progress = 0
                liftBar.progress = 0
                updateLabels()
                send(null)
            }
        }
        val buttonContainer = LinearLayout(this).apply {
            setPadding(0, sectionGap, 0, 0)
            addView(resetButton)
        }
        root.addView(buttonContainer)

        updateLabels()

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

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        super.onDestroy()
    }

    private fun updateLabels() {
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

    // Column-major 4x4: diagonal = gain * contrast, last column = contrast pivot offset + shadow lift.
    private fun apply() {
        val scale = gain * contrast
        val offset = 0.5f * (1f - contrast) + lift
        send(
            floatArrayOf(
                scale, 0f, 0f, 0f,
                0f, scale, 0f, 0f,
                0f, 0f, scale, 0f,
                offset, offset, offset, 1f
            )
        )
    }

    private fun send(m: FloatArray?) {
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
        try {
            data.writeInterfaceToken("android.ui.ISurfaceComposer")
            if (m == null) {
                data.writeInt(0)
            } else {
                data.writeInt(1)
                m.forEach { data.writeFloat(it) }
            }
            val ok = ShizukuBinderWrapper(sfBinder).transact(1015, data, null, 0)
            status.text = when {
                !ok -> "SurfaceFlinger refused the call"
                m == null -> "Reset to default display"
                else -> String.format(
                    Locale.US,
                    "Applied: contrast=%.2fx gain=%.2fx lift=%.3f",
                    contrast,
                    gain,
                    lift
                )
            }
        } catch (e: Exception) {
            status.text = "Failed: ${e.javaClass.simpleName}: ${e.message}"
        } finally {
            data.recycle()
        }
    }

    companion object {
        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 1
    }
}

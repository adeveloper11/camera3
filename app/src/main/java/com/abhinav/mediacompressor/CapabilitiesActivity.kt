package com.abhinav.mediacompressor

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.media.MediaCodecList
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Reports what this phone actually exposes to third-party apps: cameras and lenses, RAW,
 * concurrent camera pairs, vendor extensions, encoders, sensors. Useful to see why a feature
 * (e.g. the periscope lens, 8K or dual rear streaming) is or isn't available.
 */
class CapabilitiesActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val text = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            text = "Reading device capabilities…"
        }
        val copy = Button(this).apply { this.text = "Copy report" }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(copy)
            addView(ScrollView(this@CapabilitiesActivity).apply { addView(text) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(top = bars.top + pad, bottom = bars.bottom + pad)
            insets
        }

        lifecycleScope.launch {
            val report = withContext(Dispatchers.Default) { runCatching { buildReport() }.getOrElse { "Error: $it" } }
            text.text = report
            copy.setOnClickListener {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("Device report", report))
                Toast.makeText(this@CapabilitiesActivity, "Copied", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun buildReport(): String = buildString {
        appendLine("${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}) – Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
        appendLine("SoC: ${if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else "?"}")
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        appendLine("OpenGL ES: ${am.deviceConfigurationInfo.glEsVersion}   Vulkan: ${
            packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION)}")
        appendLine()

        val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        appendLine("== Cameras visible to apps: ${cm.cameraIdList.joinToString()}")
        for (id in cm.cameraIdList) appendCamera(cm, id, "")

        appendLine()
        appendLine("== Concurrent camera sets (two cameras streaming at once)")
        val sets = if (Build.VERSION.SDK_INT >= 30) cm.concurrentCameraIds else emptySet()
        if (sets.isEmpty()) appendLine("  none – dual camera falls back to the main camera")
        sets.forEach { appendLine("  ${it.joinToString(" + ")}") }

        appendLine()
        appendLine("== Video encoders")
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }.forEach { info ->
            info.supportedTypes.filter { it.startsWith("video/") }.forEach { type ->
                val v = runCatching { info.getCapabilitiesForType(type).videoCapabilities }.getOrNull()
                val hw = if (Build.VERSION.SDK_INT >= 29) (if (info.isHardwareAccelerated) "HW" else "SW") else ""
                appendLine("  ${info.name} [$type] $hw max ${v?.supportedWidths?.upper}x${v?.supportedHeights?.upper}" +
                    " up to ${v?.bitrateRange?.upper?.div(1_000_000)} Mbps")
            }
        }

        appendLine()
        appendLine("== Sensors")
        val sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        appendLine("  Barometer (auto underwater detection): ${
            if (sm.getDefaultSensor(Sensor.TYPE_PRESSURE) != null) "YES" else "no – use the manual 🌊 toggle"}")
        appendLine("  Gyroscope: ${sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null}")
    }

    private fun StringBuilder.appendCamera(cm: CameraManager, id: String, indent: String) {
        val c = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: run {
            appendLine("$indent[$id] unavailable"); return
        }
        val facing = when (c[CameraCharacteristics.LENS_FACING]) {
            CameraMetadata.LENS_FACING_FRONT -> "front"
            CameraMetadata.LENS_FACING_BACK -> "back"
            else -> "external"
        }
        val level = when (c[CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL]) {
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            else -> "EXTERNAL"
        }
        val caps = c[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]?.toSet() ?: emptySet()
        val focal = c[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.joinToString { "%.2fmm".format(it) }
        val sensor = c[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]
        val pixels = c[CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE]
        val map = c[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
        val maxJpeg = map?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
        val raw = map?.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height }
        val fps = c[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]?.joinToString { "${it.lower}-${it.upper}" }
        val zoom = if (Build.VERSION.SDK_INT >= 30) c[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE] else null

        appendLine("$indent[$id] $facing  level=$level  focal=$focal")
        appendLine("$indent   sensor ${pixels?.width}x${pixels?.height} px (${"%.1f".format((pixels?.width ?: 0) * (pixels?.height ?: 0) / 1e6)} MP), " +
            "${sensor?.width}x${sensor?.height} mm")
        appendLine("$indent   max JPEG for apps: ${maxJpeg ?: "-"}   RAW: ${raw ?: "not exposed"}   zoom: ${zoom ?: "-"}")
        appendLine("$indent   AE fps ranges: $fps")
        val flags = listOfNotNull(
            "RAW".takeIf { CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps },
            "LOGICAL_MULTI_CAMERA".takeIf { CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps },
            "MANUAL_SENSOR".takeIf { CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps },
            "BURST".takeIf { CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE in caps },
            "HIGH_SPEED_VIDEO".takeIf { CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO in caps },
            "10BIT_HDR".takeIf { Build.VERSION.SDK_INT >= 33 && CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT in caps },
            "ULTRA_HIGH_RES".takeIf { Build.VERSION.SDK_INT >= 31 && CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR in caps },
        )
        appendLine("$indent   capabilities: ${flags.joinToString().ifEmpty { "basic" }}")
        if (Build.VERSION.SDK_INT >= 31) {
            val ext = runCatching { cm.getCameraExtensionCharacteristics(id).supportedExtensions }.getOrNull().orEmpty()
            val names = ext.map {
                when (it) {
                    CameraExtensionCharacteristics.EXTENSION_AUTOMATIC -> "AUTO"
                    CameraExtensionCharacteristics.EXTENSION_BOKEH -> "BOKEH"
                    CameraExtensionCharacteristics.EXTENSION_HDR -> "HDR"
                    CameraExtensionCharacteristics.EXTENSION_NIGHT -> "NIGHT"
                    CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH -> "FACE_RETOUCH"
                    else -> it.toString()
                }
            }
            appendLine("$indent   vendor extensions for apps: ${names.joinToString().ifEmpty { "none" }}")
        }
        if (Build.VERSION.SDK_INT >= 28 && indent.isEmpty()) {
            val physical = c.physicalCameraIds
            if (physical.isNotEmpty()) {
                appendLine("$indent   physical lenses behind this camera: ${physical.joinToString()}")
                physical.forEach { appendCamera(cm, it, "$indent      ") }
            }
        }
    }
}

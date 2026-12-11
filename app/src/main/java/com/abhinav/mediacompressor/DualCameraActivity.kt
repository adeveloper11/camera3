package com.abhinav.mediacompressor

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ConcurrentCamera
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.abhinav.mediacompressor.databinding.ActivityDualCameraBinding
import java.io.File

/**
 * Dual camera: streams two cameras at once when the phone allows it (CameraX concurrent camera),
 * preferring two rear cameras (main + periscope), else rear + front. "Dual shot" captures from both;
 * each photo goes through the normal WebP pipeline.
 *
 * Most phones only allow front + back concurrently, or nothing. When no pair is available, or binding
 * fails, it falls back to the main rear camera and says so on screen – errors are shown, never hidden.
 */
class DualCameraActivity : AppCompatActivity() {

    private lateinit var b: ActivityDualCameraBinding
    private lateinit var prefs: CameraPrefs
    private val captures = mutableListOf<Pair<ImageCapture, Boolean>>() // capture, isFront

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        b = ActivityDualCameraBinding.inflate(layoutInflater)
        setContentView(b.root)
        prefs = CameraPrefs(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(top = bars.top, bottom = bars.bottom)
            insets
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, R.string.camera_permission_needed, Toast.LENGTH_LONG).show()
            finish(); return
        }
        b.btnShot.setOnClickListener { shoot() }
        b.btnClose.setOnClickListener { finish() }

        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({ bind(future.get()) }, ContextCompat.getMainExecutor(this))
    }

    private fun bind(p: ProcessCameraProvider) {
        p.unbindAll()
        captures.clear()
        val pair = choosePair(p.availableConcurrentCameraInfos)
        if (pair != null) {
            try {
                val (a, c) = pair
                val configs = listOf(config(a, b.previewA), config(c, b.previewB))
                p.bindToLifecycle(configs)
                b.previewB.visibility = View.VISIBLE
                b.info.text = "Dual: ${describe(a)} + ${describe(c)}"
                return
            } catch (e: Exception) {
                Log.e(TAG, "Concurrent bind failed", e)
                p.unbindAll()
                captures.clear()
                showFallback(p, "Dual mode failed: ${e.message}")
                return
            }
        }
        showFallback(p, getString(R.string.dual_unsupported))
    }

    /** Prefer two back cameras (main + tele), otherwise any back + front pair. */
    private fun choosePair(sets: List<List<CameraInfo>>): Pair<CameraInfo, CameraInfo>? {
        val pairs = sets.filter { it.size >= 2 }.map { it[0] to it[1] }
        return pairs.firstOrNull { (x, y) ->
            x.lensFacing == CameraSelector.LENS_FACING_BACK && y.lensFacing == CameraSelector.LENS_FACING_BACK
        } ?: pairs.firstOrNull()?.let { (x, y) ->
            // put the rear camera on top
            if (x.lensFacing == CameraSelector.LENS_FACING_FRONT) y to x else x to y
        }
    }

    private fun config(info: CameraInfo, view: PreviewView): ConcurrentCamera.SingleCameraConfig {
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setJpegQuality(100)
            .build()
        captures += capture to (info.lensFacing == CameraSelector.LENS_FACING_FRONT)
        val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(capture).build()
        return ConcurrentCamera.SingleCameraConfig(info.cameraSelector, group, this)
    }

    /** Fallback: the primary rear camera only, with a live preview. */
    private fun showFallback(p: ProcessCameraProvider, reason: String) {
        b.previewB.visibility = View.GONE
        b.info.text = reason
        try {
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(b.previewA.surfaceProvider) }
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setJpegQuality(100)
                .build()
            p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
            captures += capture to false
        } catch (e: Exception) {
            Log.e(TAG, "Fallback bind failed", e)
            b.info.text = "$reason\nCamera error: ${e.message}"
        }
    }

    private fun shoot() {
        if (captures.isEmpty()) return
        val stamp = System.currentTimeMillis()
        captures.forEachIndexed { i, (capture, front) ->
            val file = File(cacheDir, "dual_${stamp}_$i.jpg")
            val meta = ImageCapture.Metadata().apply { isReversedHorizontal = front }
            capture.takePicture(
                ImageCapture.OutputFileOptions.Builder(file).setMetadata(meta).build(),
                ContextCompat.getMainExecutor(this),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                        CaptureProcessor.photo(
                            this@DualCameraActivity, file,
                            CaptureProcessor.PhotoOptions(prefs.photoToWebp, prefs.keepOriginals, underwater = prefs.underwater),
                        )
                    }

                    override fun onError(e: ImageCaptureException) {
                        file.delete()
                        Log.e(TAG, "Dual capture $i failed", e)
                        Toast.makeText(this@DualCameraActivity, "Capture failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                })
        }
        Toast.makeText(this, "Captured ${captures.size} photo(s)", Toast.LENGTH_SHORT).show()
    }

    private fun describe(info: CameraInfo) = when (info.lensFacing) {
        CameraSelector.LENS_FACING_FRONT -> "front"
        CameraSelector.LENS_FACING_BACK -> "rear"
        else -> "external"
    }

    companion object { private const val TAG = "DualCamera" }
}

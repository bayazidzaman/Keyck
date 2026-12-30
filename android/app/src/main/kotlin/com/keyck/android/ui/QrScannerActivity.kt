package com.keyck.android.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.keyck.android.net.KeyckService
import com.keyck.android.security.CertStore
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

class QrScannerActivity : Activity() {
    companion object {
        private const val TAG = "KeyckQrScanner"
        private const val REQ_CAMERA = 42
    }

    private lateinit var textureView: TextureView
    private lateinit var hintView: TextView
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private val qrReader = QRCodeReader()
    private val handled = AtomicBoolean(false)
    @Volatile private var lastDecodeMs = 0L
    private var previewSize = Size(1280, 720)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        window.statusBarColor = Color.BLACK

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        textureView = TextureView(this)
        root.addView(textureView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Rounded viewfinder frame centered on screen
        val boxSize = UiTheme.dp(this, 240)
        val frame = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = UiTheme.dpF(this@QrScannerActivity, 18f)
                setStroke(UiTheme.dp(this@QrScannerActivity, 3), 0xDD7CE8A4.toInt())
                setColor(Color.TRANSPARENT)
            }
        }
        root.addView(frame, FrameLayout.LayoutParams(boxSize, boxSize).apply { gravity = Gravity.CENTER })

        // Close button top-right
        val closeBtn = Button(this).apply {
            text = "Close"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = UiTheme.pill(this@QrScannerActivity, 0x99000000.toInt(), 0x55FFFFFF)
            setPadding(UiTheme.dp(this@QrScannerActivity, 16), 0, UiTheme.dp(this@QrScannerActivity, 16), 0)
            setOnClickListener { finish() }
        }
        root.addView(closeBtn, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, UiTheme.dp(this, 36)).apply {
            gravity = Gravity.TOP or Gravity.END
            topMargin = UiTheme.dp(this@QrScannerActivity, 44)
            marginEnd = UiTheme.dp(this@QrScannerActivity, 18)
        })

        // Bottom hint pill
        hintView = TextView(this).apply {
            text = "Point camera at the QR code on your PC"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            background = UiTheme.pill(this@QrScannerActivity, 0xBB10141C.toInt())
            setPadding(UiTheme.dp(this@QrScannerActivity, 20), UiTheme.dp(this@QrScannerActivity, 12),
                UiTheme.dp(this@QrScannerActivity, 20), UiTheme.dp(this@QrScannerActivity, 12))
        }
        root.addView(hintView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = UiTheme.dp(this@QrScannerActivity, 52)
        })

        setContentView(root)

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        startBgThread()
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            if (textureView.isAvailable) {
                configureTransform(textureView.width, textureView.height)
                openCamera()
            } else {
                textureView.surfaceTextureListener = surfaceListener
            }
        }
    }

    override fun onPause() {
        closeCamera()
        stopBgThread()
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (textureView.isAvailable) openCamera() else textureView.surfaceTextureListener = surfaceListener
        } else {
            Toast.makeText(this, "Camera permission needed to scan QR.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            configureTransform(width, height)
            openCamera()
        }
        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
            configureTransform(width, height)
        }
        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture) = true
        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
    }

    private fun configureTransform(viewW: Int, viewH: Int) {
        if (viewW <= 0 || viewH <= 0) return
        val bufW = previewSize.height.toFloat()
        val bufH = previewSize.width.toFloat()
        val viewRatio = viewW.toFloat() / viewH.toFloat()
        val bufRatio = bufW / bufH

        var scaleX = 1f
        var scaleY = 1f
        if (bufRatio > viewRatio) {
            scaleX = bufRatio / viewRatio
        } else {
            scaleY = viewRatio / bufRatio
        }
        textureView.setTransform(Matrix().apply {
            setScale(scaleX, scaleY, viewW / 2f, viewH / 2f)
        })
    }

    private fun choosePreviewSize(cc: CameraCharacteristics): Size {
        val map = cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return Size(1280, 720)
        val sizes = map.getOutputSizes(SurfaceTexture::class.java) ?: return Size(1280, 720)
        var best = Size(1280, 720)
        var bestDiff = Int.MAX_VALUE
        for (s in sizes) {
            if (s.width > 1920 || s.height > 1080) continue
            val r = s.width.toFloat() / s.height.toFloat()
            if (r < 1.3f || r > 2.1f) continue
            val diff = kotlin.math.abs(s.width - 1280) + kotlin.math.abs(s.height - 720)
            if (diff < bestDiff) {
                bestDiff = diff
                best = s
            }
        }
        return best
    }

    private fun startBgThread() {
        bgThread = HandlerThread("KeyckCam").also {
            it.start()
            bgHandler = Handler(it.looper)
        }
    }

    private fun stopBgThread() {
        bgThread?.let {
            it.quitSafely()
            try { it.join(500) } catch (_: InterruptedException) {}
        }
        bgThread = null
        bgHandler = null
    }

    private fun openCamera() {
        try {
            val mgr = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            var chosenId: String? = null
            for (id in mgr.cameraIdList) {
                val cc = mgr.getCameraCharacteristics(id)
                if (cc.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                    chosenId = id
                    break
                }
            }
            if (chosenId == null && mgr.cameraIdList.isNotEmpty()) chosenId = mgr.cameraIdList[0]
            if (chosenId == null) { finish(); return }

            previewSize = choosePreviewSize(mgr.getCameraCharacteristics(chosenId))
            runOnUiThread {
                if (textureView.isAvailable) configureTransform(textureView.width, textureView.height)
            }

            imageReader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2).apply {
                setOnImageAvailableListener({ reader ->
                    val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                    try { decodeFrame(img) } finally { img.close() }
                }, bgHandler)
            }

            mgr.openCamera(chosenId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    startPreview()
                }
                override fun onDisconnected(camera: CameraDevice) {
                    camera.close(); cameraDevice = null
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close(); cameraDevice = null
                }
            }, bgHandler)
        } catch (t: Throwable) {
            Log.e(TAG, "openCamera error: ${t.message}")
            finish()
        }
    }

    private fun startPreview() {
        val dev = cameraDevice ?: return
        val reader = imageReader ?: return
        try {
            val st = textureView.surfaceTexture ?: return
            st.setDefaultBufferSize(previewSize.width, previewSize.height)
            val previewSurface = Surface(st)
            val readerSurface = reader.surface

            val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(previewSurface)
                addTarget(readerSurface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }

            dev.createCaptureSession(
                listOf(previewSurface, readerSurface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cameraDevice == null) return
                        captureSession = session
                        try { session.setRepeatingRequest(req.build(), null, bgHandler) } catch (_: Throwable) {}
                    }
                    override fun onConfigureFailed(session: CameraCaptureSession) {}
                },
                bgHandler
            )
        } catch (t: Throwable) {
            Log.e(TAG, "startPreview error: ${t.message}")
        }
    }

    private fun decodeFrame(img: Image) {
        if (handled.get()) return
        val now = System.currentTimeMillis()
        if (now - lastDecodeMs < 150L) return
        lastDecodeMs = now

        val yPlane = img.planes[0]
        val buf = yPlane.buffer
        val rowStride = yPlane.rowStride
        val w = img.width
        val h = img.height
        val data = ByteArray(w * h)
        if (rowStride == w) {
            buf.get(data, 0, minOf(buf.remaining(), data.size))
        } else {
            val rowBuf = ByteArray(rowStride)
            for (r in 0 until h) {
                val copyLen = minOf(rowStride, buf.remaining())
                buf.get(rowBuf, 0, copyLen)
                System.arraycopy(rowBuf, 0, data, r * w, w)
            }
        }

        val bitmap = BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false)))
        try {
            val res = qrReader.decode(bitmap)
            res.text?.let { handleQrText(it) }
        } catch (_: Throwable) {
        } finally {
            qrReader.reset()
        }
    }

    private fun handleQrText(text: String) {
        try {
            val obj = JSONObject(text)
            if (obj.optInt("v", 0) != 1) return
            val pcFp = obj.getString("fp")
            val secretHex = obj.getString("s")
            val expUnix = obj.getLong("e")
            if (pcFp.length != 64 || secretHex.length != 32) return

            if (System.currentTimeMillis() > expUnix * 1000L) {
                runOnUiThread { hintView.text = "QR expired — waiting for refresh on PC" }
                return
            }
            if (!handled.compareAndSet(false, true)) return

            val store = CertStore(this)
            if (store.isPaired) {
                runOnUiThread {
                    Toast.makeText(this, "Already paired. Unpair first to switch PC.", Toast.LENGTH_LONG).show()
                    finish()
                }
                return
            }

            val secretBytes = CertStore.fromHex(secretHex)
            store.setPendingQr(pcFp, secretBytes, expUnix)
            KeyckService.setPendingQrOnService(pcFp, secretBytes, expUnix)

            runOnUiThread {
                Toast.makeText(this, "QR scanned — pairing now!", Toast.LENGTH_SHORT).show()
                finish()
            }
        } catch (_: Throwable) {
        }
    }

    private fun closeCamera() {
        try { captureSession?.close() } catch (_: Throwable) {}
        captureSession = null
        try { cameraDevice?.close() } catch (_: Throwable) {}
        cameraDevice = null
        try { imageReader?.close() } catch (_: Throwable) {}
        imageReader = null
    }
}

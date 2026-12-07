package com.sudhansh6.lumo

import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/** Only the luminance plane reaches ZXing. YUV_420_888 guarantees a Y pixel stride of 1; rows may be padded. */
internal class LocalPayQrDecoder {
    private val reader = QRCodeReader()
    private var y = ByteArray(0)

    fun read(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): String? {
        if (pixelStride != 1 || width < 1 || height < 1 || rowStride < width) return null
        val size = (height - 1L) * rowStride + width
        if (size > buffer.remaining() || size > 4_194_304) return null
        val count = size.toInt()
        if (y.size < count) y = ByteArray(count)
        buffer.duplicate().get(y, 0, count)
        val source = PlanarYUVLuminanceSource(y, rowStride, height, 0, 0, width, height, false)
        return try { reader.decode(BinaryBitmap(HybridBinarizer(source))).text } catch (_: ReaderException) { null }
        finally { reader.reset() }
    }
}

/** One foreground session. Only the worker reads frames; only the main thread starts/stops CameraX. */
internal class LocalPayQrScanner(
    private val activity: ComponentActivity,
    private val onRead: (UpiPayRequest?) -> Unit,
    private val onFailure: () -> Unit
) : AutoCloseable {
    private val main = ContextCompat.getMainExecutor(activity)
    private val worker = Executors.newSingleThreadExecutor()
    private val preview = Preview.Builder().build()
    private val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
    private val decoder = LocalPayQrDecoder()
    private var provider: ProcessCameraProvider? = null
    private var states: LiveData<CameraState>? = null
    private val stateObserver = Observer<CameraState> { if (!closed && it.error != null) onFailure() }
    @Volatile private var closed = false
    private var delivered = false // analysis executor only

    fun start(view: PreviewView) {
        try {
            preview.setSurfaceProvider(view.surfaceProvider)
            analysis.setAnalyzer(worker, ::analyze)
            val future = ProcessCameraProvider.getInstance(activity)
            future.addListener({
                if (!closed) {
                    if (activity.phoneLocked()) onFailure() else try {
                        val cameras = future.get()
                        provider = cameras
                        val camera = cameras.bindToLifecycle(activity, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                        states = camera.cameraInfo.cameraState
                        states?.observe(activity, stateObserver)
                    } catch (_: Exception) { onFailure() }
                }
            }, main)
        } catch (_: RuntimeException) { onFailure() }
    }

    private fun analyze(image: ImageProxy) {
        try {
            if (closed || delivered) return
            val plane = image.planes.firstOrNull() ?: return
            val text = decoder.read(plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride) ?: return
            val request = UpiPayRequest.parse(text)
            delivered = true
            main.execute { if (!closed) onRead(request) }
        } catch (_: RuntimeException) {
            main.execute { if (!closed) onFailure() }
        } finally { image.close() }
    }

    override fun close() {
        if (closed) return
        closed = true
        states?.removeObserver(stateObserver)
        analysis.clearAnalyzer()
        provider?.unbind(preview, analysis) // Never unbind another Lumo capture session.
        worker.shutdown()
    }
}

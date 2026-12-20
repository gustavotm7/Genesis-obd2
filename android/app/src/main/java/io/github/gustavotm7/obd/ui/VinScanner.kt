package io.github.gustavotm7.obd.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import io.github.gustavotm7.obd.vin.Vin
import io.github.gustavotm7.obd.vin.VinStabiliser
import java.util.concurrent.Executors

/**
 * Full-screen VIN scanner: live camera, on-device text recognition (windshield plate) and barcode
 * reading (door-jamb sticker), validated with the VIN check digit. Calls [onResult] with the VIN
 * the user accepts.
 */
@Composable
fun VinScannerDialog(onDismiss: () -> Unit, onResult: (String) -> Unit) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; if (!it) onDismiss() }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (granted) Scanner(onDismiss, onResult)
        }
    }
}

@androidx.annotation.OptIn(ExperimentalGetImage::class)
@Composable
private fun Scanner(onDismiss: () -> Unit, onResult: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var live by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<VinStabiliser.Result?>(null) }
    var copied by remember { mutableStateOf(false) }
    var torch by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val stabiliser = remember { VinStabiliser() }

    DisposableEffect(Unit) {
        val executor = Executors.newSingleThreadExecutor()
        val text = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val barcodes = BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(
                Barcode.FORMAT_CODE_39, Barcode.FORMAT_CODE_128, Barcode.FORMAT_DATA_MATRIX,
                Barcode.FORMAT_QR_CODE, Barcode.FORMAT_PDF417,
            ).build(),
        )
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(executor) { proxy ->
                val media = proxy.image
                if (media == null || result != null) { proxy.close(); return@setAnalyzer }
                val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                val b = barcodes.process(image)
                val t = text.process(image)
                Tasks.whenAllComplete(b, t).addOnCompleteListener {
                    // Models not ready yet (first use: Play services is downloading them), or missing.
                    val err = t.exception ?: b.exception
                    problem = if (err != null && t.exception != null) {
                        "Text recognition not ready: ${err.message ?: "Google Play services is downloading the model"}. Keep this open for a moment (needs internet the first time)."
                    } else null
                    // Task.result throws on a failed task, so check first.
                    val codes: List<Barcode> = if (b.isSuccessful) b.result.orEmpty() else emptyList()
                    val fromCode = codes.flatMap { Vin.candidates(it.rawValue ?: "") }
                    val fromText = (if (t.isSuccessful) t.result else null)?.let { Vin.candidates(it.text) } ?: emptyList()
                    val r = stabiliser.offer(fromCode, fromBarcode = true) ?: stabiliser.offer(fromText)
                    live = (fromCode + fromText).firstOrNull() ?: live
                    if (r != null && result == null) result = r
                    proxy.close()
                }
            }
            provider.unbindAll()
            camera = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            runCatching { providerFuture.get().unbindAll() }
            text.close()
            barcodes.close()
            executor.shutdown()
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ previewView }, Modifier.fillMaxSize())
        // Aim box
        Box(
            Modifier.align(Alignment.Center).fillMaxWidth(0.9f).height(110.dp)
                .border(2.dp, if (result != null) Palette.ok else Color.White.copy(alpha = 0.8f), RoundedCornerShape(12.dp)),
        )
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BigOutlinedButton("Cancel", onDismiss, Modifier.weight(1f))
            BigOutlinedButton(if (torch) "Torch off" else "Torch", {
                torch = !torch
                camera?.cameraControl?.enableTorch(torch)
            }, Modifier.weight(1f))
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                .background(Palette.bg.copy(alpha = 0.92f)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val r = result
            problem?.let { Text(it, color = Palette.warn, style = MaterialTheme.typography.bodySmall) }
            if (r == null) {
                Text("Aim at the VIN plate through the windshield, or the barcode on the door-jamb sticker.", color = Palette.ink)
                Text(live ?: "Looking for a VIN…", style = Mono.copy(fontSize = 20.sp), color = Palette.muted)
            } else {
                Text(r.vin, style = Mono.copy(fontSize = 26.sp), fontWeight = FontWeight.Bold, color = Palette.ink)
                Text(
                    (if (r.fromBarcode) "Read from the barcode" else "Read from text") + " · " +
                        if (r.checkDigitOk) "check digit valid" else "check digit not valid: compare with the plate",
                    color = if (r.checkDigitOk) Palette.ok else Palette.warn,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigOutlinedButton("Rescan", { stabiliser.reset(); result = null; live = null; copied = false }, Modifier.weight(1f))
                    BigOutlinedButton(if (copied) "Copied" else "Copy", {
                        copyToClipboard(context, "VIN", r.vin)
                        copied = true
                    }, Modifier.weight(1f))
                    BigButton("Use VIN", { onResult(r.vin) }, Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

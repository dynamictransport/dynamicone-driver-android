package com.dynamictransport.dynamicone.feature.stock

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.NoPhotography
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.feature.common.ActionBar
import com.dynamictransport.dynamicone.feature.documents.scan.CameraPermission
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-screen barcode reader (docs/34 §6). The camera permission is asked only here, after the technician tapped
 * *Scan barcode*; without it the code can still be typed. The first code read is handed to [onScanned] once.
 */
@Composable
fun BarcodeScannerScreen(
    onScanned: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var permission by remember { mutableStateOf(context.cameraPermission()) }
    var permissionRequested by rememberSaveable { mutableStateOf(false) }
    var cameraUnavailable by remember { mutableStateOf(false) }
    var torchOn by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permission = when {
            granted -> CameraPermission.GRANTED
            activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA) ->
                CameraPermission.BLOCKED
            else -> CameraPermission.DENIED
        }
    }
    // The camera may have been allowed in the system settings meanwhile.
    LifecycleResumeEffect(Unit) {
        if (context.cameraPermission() == CameraPermission.GRANTED) permission = CameraPermission.GRANTED
        onPauseOrDispose {}
    }
    LaunchedEffect(permission) {
        if (permission != CameraPermission.GRANTED && !permissionRequested) {
            permissionRequested = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    BackHandler(onBack = onClose)

    val showCamera = permission == CameraPermission.GRANTED && !cameraUnavailable
    Scaffold(
        topBar = {
            DriverTopBar(
                title = stringResource(R.string.stock_scan),
                onBack = onClose,
                backContentDescription = stringResource(R.string.common_back),
                actions = {
                    if (showCamera) {
                        IconButton(onClick = { torchOn = !torchOn }, modifier = Modifier.size(56.dp).testTag("stock_scan_torch")) {
                            Icon(
                                if (torchOn) Icons.Filled.FlashlightOn else Icons.Filled.FlashlightOff,
                                contentDescription = stringResource(if (torchOn) R.string.scan_torch_off else R.string.scan_torch_on),
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            ActionBar {
                when {
                    showCamera -> Unit
                    cameraUnavailable -> Unit
                    permission == CameraPermission.BLOCKED -> PrimaryActionButton(
                        text = stringResource(R.string.scan_permission_settings),
                        onClick = {
                            try {
                                context.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                                )
                            } catch (_: ActivityNotFoundException) {
                                // No settings screen on this device; typing the code keeps working.
                            }
                        },
                    )
                    else -> PrimaryActionButton(
                        text = stringResource(R.string.scan_permission_allow),
                        onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    )
                }
                SecondaryActionButton(
                    text = stringResource(R.string.stock_scan_type_instead),
                    onClick = onClose,
                    modifier = Modifier.testTag("stock_scan_close"),
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).testTag("stock_scanner")) {
            when {
                showCamera -> {
                    BarcodeCameraPreview(
                        torchOn = torchOn,
                        onScanned = onScanned,
                        onCameraUnavailable = { cameraUnavailable = true },
                        modifier = Modifier.fillMaxSize(),
                    )
                    Text(
                        text = stringResource(R.string.stock_scan_hint),
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.6f))
                            .padding(16.dp),
                    )
                }
                cameraUnavailable -> ScannerMessage(Icons.Filled.NoPhotography, stringResource(R.string.stock_scan_camera_unavailable), null)
                else -> ScannerMessage(
                    Icons.Filled.PhotoCamera,
                    stringResource(R.string.scan_permission_title),
                    stringResource(R.string.stock_scan_permission_body),
                )
            }
        }
    }
}

@Composable
private fun ScannerMessage(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String?) {
    Column(Modifier.fillMaxSize().readableWidth().padding(Dimens.ScreenPadding)) {
        Spacer(Modifier.height(12.dp))
        EmptyState(icon, title, body)
    }
}

private fun Context.cameraPermission(): CameraPermission =
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
        CameraPermission.GRANTED
    } else {
        CameraPermission.DENIED
    }

/** CameraX preview whose frames are read for a barcode off the main thread; only the latest frame is kept. */
@Composable
private fun BarcodeCameraPreview(
    torchOn: Boolean,
    onScanned: (String) -> Unit,
    onCameraUnavailable: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnScanned by rememberUpdatedState(onScanned)
    val latestOnUnavailable by rememberUpdatedState(onCameraUnavailable)
    val latestTorchOn by rememberUpdatedState(torchOn)
    val controller = remember(context) { barcodeCameraController(context) }

    DisposableEffect(controller, lifecycleOwner) {
        val analysisExecutor = Executors.newSingleThreadExecutor()
        val mainExecutor = ContextCompat.getMainExecutor(context)
        controller.setImageAnalysisAnalyzer(
            analysisExecutor,
            BarcodeFrameAnalyzer { code -> mainExecutor.execute { latestOnScanned(code) } },
        )
        controller.bindToLifecycle(lifecycleOwner)
        val initialization = controller.initializationFuture
        initialization.addListener(
            {
                val available = runCatching {
                    initialization.get()
                    controller.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                }.getOrDefault(false)
                if (available) controller.enableTorch(latestTorchOn) else latestOnUnavailable()
            },
            mainExecutor,
        )
        onDispose {
            controller.clearImageAnalysisAnalyzer()
            controller.unbind()
            analysisExecutor.shutdown()
        }
    }

    LaunchedEffect(controller, torchOn) {
        controller.enableTorch(torchOn)
    }

    AndroidView(
        factory = { viewContext ->
            PreviewView(viewContext).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                this.controller = controller
            }
        },
        modifier = modifier,
    )
}

private fun barcodeCameraController(context: Context): LifecycleCameraController =
    LifecycleCameraController(context).apply {
        cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
        setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
        imageAnalysisResolutionSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(Size(ANALYSIS_WIDTH, ANALYSIS_HEIGHT), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
            )
            .build()
        imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
        imageAnalysisOutputImageFormat = ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888
        isTapToFocusEnabled = true
    }

private const val ANALYSIS_WIDTH = 1280
private const val ANALYSIS_HEIGHT = 960

/** Hands the first code found to [onCode] and ignores every later frame (one scan, one result). */
internal class BarcodeFrameAnalyzer(private val onCode: (String) -> Unit) : ImageAnalysis.Analyzer {

    private val decoder = BarcodeDecoder()
    private val delivered = AtomicBoolean(false)

    override fun analyze(image: ImageProxy) {
        image.use { frame ->
            if (delivered.get()) return
            val plane = frame.planes.firstOrNull() ?: return
            val width = frame.width
            val height = frame.height
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val luma = ByteArray(width * height)
            for (row in 0 until height) {
                val position = row * rowStride
                if (position + width > buffer.limit()) return
                buffer.position(position)
                buffer.get(luma, row * width, width)
            }
            val code = decoder.decode(luma, width, height) ?: return
            if (delivered.compareAndSet(false, true)) onCode(code)
        }
    }
}

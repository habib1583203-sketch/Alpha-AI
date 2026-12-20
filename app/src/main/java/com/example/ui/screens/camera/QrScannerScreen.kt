package com.example.ui.screens.camera

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.theme.*
import com.example.util.QrLinkSafetyHelper
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalGetImage::class)
@Composable
fun QrScannerScreen(
    onUseScannedInChat: (String) -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = remember(context) { context.findActivity() }
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasRequestedPermissionOnce by remember { mutableStateOf(false) }
    var isPermanentlyDenied by remember { mutableStateOf(false) }
    var permissionError by remember { mutableStateOf<String?>(null) }
    var scannerError by remember { mutableStateOf<String?>(null) }
    var scannedValue by remember { mutableStateOf<String?>(null) }
    var scannedFormat by remember { mutableStateOf("QR Code") }
    var boundCameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val isScanningFlag = remember { AtomicBoolean(true) }
    val isDisposedFlag = remember { AtomicBoolean(false) }

    LaunchedEffect(scannedValue) {
        isScanningFlag.set(scannedValue == null)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasRequestedPermissionOnce = true
        hasCameraPermission = granted
        if (!granted) {
            val permanentlyDenied = activity != null &&
                !ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.CAMERA
                )
            isPermanentlyDenied = permanentlyDenied
            permissionError = if (permanentlyDenied) {
                "Camera permission is permanently denied. Open App Settings and enable Camera access to scan QR codes and barcodes."
            } else {
                "Camera permission was denied. Grant access in this screen or app settings to scan QR codes and barcodes."
            }
        } else {
            isPermanentlyDenied = false
            permissionError = null
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission && !hasRequestedPermissionOnce) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val barcodeScanner = remember { BarcodeScanning.getClient() }

    LaunchedEffect(hasCameraPermission) {
        if (!hasCameraPermission) return@LaunchedEffect
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener(
            {
                if (isDisposedFlag.get()) return@addListener
                try {
                    val cameraProvider = providerFuture.get()
                    boundCameraProvider = cameraProvider
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val imageAnalysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()

                    imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        val mediaImage = imageProxy.image
                        if (mediaImage != null && isScanningFlag.get() && !isDisposedFlag.get()) {
                            val inputImage = InputImage.fromMediaImage(
                                mediaImage,
                                imageProxy.imageInfo.rotationDegrees
                            )
                            barcodeScanner.process(inputImage)
                                .addOnSuccessListener { barcodes ->
                                    if (isDisposedFlag.get()) return@addOnSuccessListener
                                    val first = barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }
                                    if (first != null && isScanningFlag.compareAndSet(true, false)) {
                                        val value = first.rawValue!!.trim()
                                        val format = QrLinkSafetyHelper.formatBarcodeName(first.format)
                                        mainExecutor.execute {
                                            if (!isDisposedFlag.get()) {
                                                scannedValue = value
                                                scannedFormat = format
                                            }
                                        }
                                    }
                                }
                                .addOnFailureListener { e ->
                                    val msg = e.localizedMessage ?: "Barcode analyzer failed."
                                    mainExecutor.execute {
                                        if (!isDisposedFlag.get()) {
                                            scannerError = msg
                                        }
                                    }
                                }
                                .addOnCompleteListener {
                                    imageProxy.close()
                                }
                        } else {
                            imageProxy.close()
                        }
                    }

                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        imageAnalysis
                    )
                    scannerError = null
                } catch (e: Exception) {
                    scannerError = e.localizedMessage ?: "Camera preview unavailable on this device."
                }
            },
            mainExecutor
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            isDisposedFlag.set(true)
            isScanningFlag.set(false)
            try {
                boundCameraProvider?.unbindAll()
            } catch (_: Exception) {
            }
            boundCameraProvider = null
            try {
                barcodeScanner.close()
            } catch (_: Exception) {
            }
            analysisExecutor.shutdown()
        }
    }

    QrScannerContent(
        hasCameraPermission = hasCameraPermission,
        isPermanentlyDenied = isPermanentlyDenied,
        permissionError = permissionError,
        scannerError = scannerError,
        scannedValue = scannedValue,
        scannedFormat = scannedFormat,
        onBack = onBack,
        onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
        onOpenAppSettings = {
            try {
                val intent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)
                )
                context.startActivity(intent)
            } catch (_: Exception) {
                Toast.makeText(context, "Unable to open App Settings.", Toast.LENGTH_SHORT).show()
            }
        },
        onScanAgain = {
            scannedValue = null
            isScanningFlag.set(true)
        },
        onCopyText = { text ->
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Scanned Code", text))
            Toast.makeText(context, "Copied scanned text", Toast.LENGTH_SHORT).show()
        },
        onUseScannedInChat = onUseScannedInChat,
        onOpenExternalUrl = { url ->
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                context.startActivity(intent)
            } catch (_: Exception) {
                Toast.makeText(
                    context,
                    "No app available to open this link.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        },
        cameraPreview = {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize()
            )
        }
    )
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrScannerContent(
    hasCameraPermission: Boolean,
    isPermanentlyDenied: Boolean,
    permissionError: String?,
    scannerError: String?,
    scannedValue: String?,
    scannedFormat: String,
    onBack: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onScanAgain: () -> Unit,
    onCopyText: (String) -> Unit,
    onUseScannedInChat: (String) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    cameraPreview: @Composable () -> Unit = {}
) {
    var showOpenLinkDialog by remember(scannedValue) { mutableStateOf(false) }

    val evaluated = remember(scannedValue) {
        scannedValue?.let { QrLinkSafetyHelper.evaluate(it) }
    }
    val isScanningActive = scannedValue == null

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "QR & Barcode Scanner",
                        color = AlphaSoftWhite,
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("qr_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = AlphaSoftWhite
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaDeepBlack)
            )
        },
        containerColor = AlphaDeepBlack
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(AlphaDeepBlack)
        ) {
            if (!hasCameraPermission) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                        .testTag("qr_permission_denied_state"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.QrCodeScanner,
                        contentDescription = null,
                        tint = AlphaGold,
                        modifier = Modifier.size(60.dp)
                    )
                    Text(
                        text = if (isPermanentlyDenied) "Camera Access Blocked" else "Camera Permission Needed",
                        color = AlphaSoftWhite,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                    Text(
                        text = permissionError
                            ?: "Allow camera access to scan QR codes and barcodes on-device using free Google ML Kit.",
                        color = AlphaGray,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center
                    )
                    if (isPermanentlyDenied) {
                        Button(
                            onClick = onOpenAppSettings,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("qr_open_settings_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AlphaGold,
                                contentColor = AlphaDeepBlack
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Open App Settings", fontWeight = FontWeight.Bold)
                        }
                        TextButton(
                            onClick = onRequestPermission,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("qr_retry_permission_button")
                        ) {
                            Text("Try Permission Prompt Again", color = AlphaChampagneGold)
                        }
                    } else {
                        Button(
                            onClick = onRequestPermission,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("qr_grant_camera_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AlphaGold,
                                contentColor = AlphaDeepBlack
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Grant Camera Permission", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else {
                cameraPreview()

                Surface(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(14.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = AlphaDeepBlack.copy(alpha = 0.78f),
                    border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.55f))
                ) {
                    Text(
                        text = if (isScanningActive) "ON-DEVICE ML KIT • POINT AT CODE" else "DETECTED: $scannedFormat",
                        color = AlphaGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }

                if (scannerError != null) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 16.dp, vertical = 56.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = AlphaError.copy(alpha = 0.22f),
                        border = BorderStroke(1.dp, AlphaError)
                    ) {
                        Text(
                            text = scannerError,
                            color = AlphaSoftWhite,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                if (evaluated != null) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(16.dp)
                            .navigationBarsPadding()
                            .testTag("qr_result_card"),
                        shape = RoundedCornerShape(18.dp),
                        color = AlphaCharcoal.copy(alpha = 0.96f),
                        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.55f))
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = scannedFormat,
                                    color = AlphaGold,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                TextButton(
                                    onClick = onScanAgain,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("qr_scan_again_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = null,
                                        tint = AlphaChampagneGold,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Scan Again", color = AlphaChampagneGold)
                                }
                            }

                            if (evaluated.isUrl && !evaluated.host.isNullOrBlank()) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("qr_result_host_badge"),
                                    shape = RoundedCornerShape(10.dp),
                                    color = AlphaDeepBlack,
                                    border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.45f))
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                        Text(
                                            text = "DESTINATION HOST",
                                            color = AlphaGray,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = evaluated.host,
                                            color = AlphaGold,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            Text(
                                text = evaluated.rawValue,
                                color = AlphaSoftWhite,
                                fontSize = 14.sp,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("qr_scanned_value_text")
                            )

                            if (!evaluated.warningMessage.isNullOrBlank()) {
                                Surface(
                                    modifier = Modifier.testTag("qr_warning_banner"),
                                    shape = RoundedCornerShape(10.dp),
                                    color = AlphaError.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, AlphaError.copy(alpha = 0.6f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Warning,
                                            contentDescription = "Safety warning",
                                            tint = AlphaError,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = evaluated.warningMessage,
                                            color = AlphaSoftWhite,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { onCopyText(evaluated.rawValue) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("qr_copy_button"),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.5f)),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaChampagneGold)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Copy")
                                }

                                OutlinedButton(
                                    onClick = { onUseScannedInChat(evaluated.rawValue) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("qr_send_to_chat_button"),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.5f)),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaSoftWhite)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Send,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Ask AI")
                                }
                            }

                            if (evaluated.isSafeExternalLink) {
                                Button(
                                    onClick = { showOpenLinkDialog = true },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("qr_open_link_button"),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = AlphaGold,
                                        contentColor = AlphaDeepBlack
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Open External Link", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showOpenLinkDialog && evaluated != null && evaluated.isSafeExternalLink) {
        AlertDialog(
            onDismissRequest = { showOpenLinkDialog = false },
            containerColor = AlphaCharcoal,
            title = {
                Text(
                    text = "Open External Link?",
                    color = AlphaSoftWhite,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "You are about to leave Alpha AI and open this scanned link in your browser:",
                        color = AlphaGray,
                        fontSize = 13.sp
                    )
                    if (!evaluated.host.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = AlphaDeepBlack,
                            border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.7f))
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) {
                                Text(
                                    text = "DESTINATION HOST",
                                    color = AlphaGray,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = evaluated.host,
                                    color = AlphaGold,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.testTag("qr_dialog_host_text")
                                )
                            }
                        }
                    }
                    if (!evaluated.warningMessage.isNullOrBlank()) {
                        Text(
                            text = evaluated.warningMessage,
                            color = AlphaError,
                            fontSize = 12.sp
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = AlphaDeepBlack,
                        border = BorderStroke(1.dp, AlphaHairline)
                    ) {
                        Text(
                            text = evaluated.rawValue,
                            color = AlphaSoftWhite,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showOpenLinkDialog = false
                        onOpenExternalUrl(evaluated.rawValue)
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("qr_confirm_open_link_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaGold,
                        contentColor = AlphaDeepBlack
                    )
                ) {
                    Text("Open Link", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showOpenLinkDialog = false },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("qr_cancel_open_link_button")
                ) {
                    Text("Cancel", color = AlphaGray)
                }
            }
        )
    }
}

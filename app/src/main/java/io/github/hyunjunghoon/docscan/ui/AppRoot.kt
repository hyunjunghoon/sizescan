package io.github.hyunjunghoon.docscan.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.google.android.play.core.review.ReviewManagerFactory
import io.github.hyunjunghoon.docscan.ExportUi
import io.github.hyunjunghoon.docscan.MainViewModel
import io.github.hyunjunghoon.docscan.R
import io.github.hyunjunghoon.docscan.ads.Ads
import io.github.hyunjunghoon.docscan.data.ExportFormat

private const val PRIVACY_POLICY_URL = "https://hyunjunghoon.github.io/sizescan/privacy.html"

/** The developer contact address shown on the Play listing; "Send feedback" opens a mail to it. */
private const val FEEDBACK_EMAIL = "chaosk07@gmail.com"
private const val PLAY_STORE_URL = "https://play.google.com/store/apps/details?id="

@Composable
fun AppRoot(vm: MainViewModel) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val docs by vm.docs.collectAsStateWithLifecycle()
    val openId by vm.openDocId.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val export by vm.export.collectAsStateWithLifecycle()
    val privacyRequired by Ads.privacyOptionsRequired.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val doc = docs.firstOrNull { it.id == openId }

    LaunchedEffect(Unit) {
        vm.messages.collect { m ->
            snackbar.showSnackbar(
                context.getString(m.res, *m.args.toTypedArray()),
                withDismissAction = m.long,
                duration = if (m.long) SnackbarDuration.Long else SnackbarDuration.Short,
            )
        }
    }

    // Which document new pages go into (null = new document). Saved across process death.
    var addTarget by rememberSaveable { mutableStateOf<String?>(null) }

    val scanLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            val uris = GmsDocumentScanningResult.fromActivityResultIntent(r.data)?.pages?.map { it.imageUri }.orEmpty()
            if (uris.isNotEmpty()) vm.importImages(uris, addTarget, fromScanner = true)
        }
    }
    val photoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(30)) { uris ->
        if (uris.isNotEmpty()) vm.importImages(uris, addTarget, fromScanner = false)
    }
    val pdfLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // From the home screen the PDF was picked to make it smaller, so ask for the size next.
        if (uri != null) vm.importPdf(uri, addTarget, askSize = addTarget == null)
    }
    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        uri?.let(vm::saveTo)
    }
    val saveJpg = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        uri?.let(vm::saveTo)
    }
    val saveFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(vm::saveToFolder)
    }

    val scanner = remember {
        GmsDocumentScanning.getClient(
            GmsDocumentScannerOptions.Builder()
                .setGalleryImportAllowed(true)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                .build(),
        )
    }
    val startScan: (String?) -> Unit = { target ->
        addTarget = target
        scanner.getStartScanIntent(activity)
            .addOnSuccessListener { scanLauncher.launch(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { vm.message(R.string.scan_unavailable) }
    }
    val pickPhotos: (String?) -> Unit = { target ->
        addTarget = target
        photoLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    val pickPdf: (String?) -> Unit = { target ->
        addTarget = target
        runCatching { pdfLauncher.launch(arrayOf("application/pdf")) }.onFailure { vm.message(R.string.pdf_failed) }
    }

    var showExportSheet by rememberSaveable { mutableStateOf(false) }
    var showHelp by rememberSaveable { mutableStateOf(vm.helpPending) }
    var photoPicked by rememberSaveable { mutableStateOf(false) }
    val askSize by vm.askSize.collectAsStateWithLifecycle()
    LaunchedEffect(askSize, doc?.id) {
        if (askSize != null && askSize == doc?.id) {
            // A file shared into a fresh install: the task comes first, the guide waits for the next start.
            showHelp = false
            photoPicked = doc?.source == null
            showExportSheet = true
            vm.askSizeShown()
        }
    }
    var showTheme by rememberSaveable { mutableStateOf(false) }
    val themeMode by vm.themeMode.collectAsStateWithLifecycle()

    if (doc != null) {
        BackHandler { vm.openDoc(null) }
        DocScreen(
            doc = doc,
            snackbar = snackbar,
            onBack = { vm.openDoc(null) },
            onRename = { vm.rename(doc.id, it) },
            onDelete = { vm.deleteDoc(doc.id) },
            onDeletePage = { vm.deletePage(doc.id, it) },
            onAddScan = { startScan(doc.id) },
            onAddPhotos = { pickPhotos(doc.id) },
            onAddPdf = { pickPdf(doc.id) },
            onExport = { photoPicked = false; showExportSheet = true },
            busy = busy,
            onRotatePage = { vm.rotatePage(doc.id, it) },
            onMovePage = { page, by -> vm.movePage(doc.id, page, by) },
        )
    } else {
        HomeScreen(
            docs = docs,
            busy = busy,
            snackbar = snackbar,
            showPrivacy = privacyRequired,
            onPrivacy = { Ads.showPrivacyOptions(activity) },
            onPrivacyPolicy = {
                runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_POLICY_URL))) }
            },
            onOpen = { vm.openDoc(it) },
            onScan = { startScan(null) },
            onPhotos = { pickPhotos(null) },
            onPdf = { pickPdf(null) },
            onHelp = { showHelp = true },
            onTheme = { showTheme = true },
            onShareApp = {
                val text = context.getString(R.string.share_app_text, PLAY_STORE_URL + context.packageName)
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                runCatching { activity.startActivity(Intent.createChooser(send, null)) }
            },
            onFeedback = {
                val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
                val mail = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
                    .putExtra(Intent.EXTRA_EMAIL, arrayOf(FEEDBACK_EMAIL))
                    .putExtra(Intent.EXTRA_SUBJECT, "SizeScan ${version.orEmpty()} feedback".replace("  ", " "))
                runCatching { activity.startActivity(mail) }.onFailure { vm.message(R.string.no_email_app) }
            },
        )
    }

    if (showHelp) HelpDialog(onDismiss = { showHelp = false; vm.markHelpSeen() })
    if (showTheme) {
        ThemeDialog(
            current = themeMode,
            onPick = { vm.setThemeMode(it); showTheme = false },
            onDismiss = { showTheme = false },
        )
    }

    if (showExportSheet && doc != null) {
        val pdf = doc.source != null
        val firstPhoto = photoPicked && vm.nothingExportedYet
        ExportSheet(
            initialFormat = if (pdf) ExportFormat.PDF else if (firstPhoto) ExportFormat.JPG else vm.lastFormat,
            initialLimitKb = if (pdf) vm.pdfLimitKb else if (firstPhoto) MainViewModel.DEFAULT_PHOTO_KB else vm.lastLimitKb,
            initialMinKb = if (pdf) vm.pdfMinKb else vm.lastMinKb,
            currentBytes = doc.originalBytes,
            onDismiss = { showExportSheet = false },
            onCreate = { format, kb, minKb ->
                showExportSheet = false
                vm.export(doc, format, kb, minKb)
            },
        )
    }

    when (val s = export) {
        is ExportUi.Running -> ExportProgressDialog(s.done, s.total)
        is ExportUi.Done -> {
            ExportResultDialog(
                result = s.result,
                onShare = { shareFiles(context, s.result.files, s.result.format) },
                onOpen = { if (!openFile(context, s.result.files[0], s.result.format)) vm.message(R.string.open_failed) },
                onSave = {
                    val files = s.result.files
                    when {
                        files.size > 1 -> saveFolder.launch(null)
                        s.result.format == ExportFormat.PDF -> savePdf.launch(files[0].name)
                        else -> saveJpg.launch(files[0].name)
                    }
                },
                onClose = {
                    val showAd = s.showAd
                    if (vm.closeExport()) {
                        val manager = ReviewManagerFactory.create(activity)
                        manager.requestReviewFlow().addOnCompleteListener { task ->
                            if (task.isSuccessful) manager.launchReviewFlow(activity, task.result)
                        }
                    } else if (showAd) {
                        // Natural break: the user has finished with the file.
                        Ads.maybeShowInterstitial(activity)
                    }
                },
            )
        }
        ExportUi.Hidden -> Unit
    }
}

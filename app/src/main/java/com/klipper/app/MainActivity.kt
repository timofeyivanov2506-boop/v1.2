package com.klipper.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.klipper.app.ui.Actions
import com.klipper.app.ui.KlipperScreen
import com.klipper.app.ui.KlipperTheme

class MainActivity : ComponentActivity() {
    private val vm by lazy { MainViewModel.shared(application) }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private var pendingShare: Intent? = null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingShare = intent
    }

    override fun onPostResume() {
        super.onPostResume()
        pendingShare?.let(::acceptShare)
        pendingShare = null
        requestNotificationsOnce()
    }

    private fun acceptShare(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        vm.acceptShare(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty())
    }

    private fun requestNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(this,
                Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("klipper", MODE_PRIVATE)
        if (prefs.getBoolean("notifications_requested", false)) return
        prefs.edit().putBoolean("notifications_requested", true).apply()
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) pendingShare = intent
        setContent {
            KlipperTheme {
                val state = vm.state.collectAsStateWithLifecycle().value
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) {
                        runCatching {
                            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        vm.setVideo(uri)
                    }
                }
                val bannerPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) vm.setBanner(uri)
                }
                KlipperScreen(
                    state,
                    Actions(
                        pickVideo = { picker.launch(arrayOf("video/*")) },
                        pickBanner = { bannerPicker.launch(arrayOf("image/*", "video/*")) },
                        removeBanner = vm::removeBanner,
                        setLink = vm::setLink,
                        start = vm::start,
                        cancel = vm::cancel,
                        settings = vm::updateSettings,
                        setTab = vm::setTab,
                        toggleSelect = vm::toggleSelect,
                        selectAll = vm::selectAll,
                        replaceSelected = vm::replaceSelected,
                        saveClip = vm::saveClip,
                        saveAll = vm::saveAll,
                        makeZip = vm::makeZip,
                        share = { uri, mime ->
                            startActivity(
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).apply {
                                        type = mime
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }, "Поделиться"
                                )
                            )
                        },
                        clearHistory = vm::clearHistory,
                        clearMessage = vm::clearMessage,
                        configureAuto = vm::configureAuto, openEditor = vm::openEditor, prepareEditor = vm::prepareEditor, closeEditor = vm::closeEditor, applyEdit = vm::applyEdit
                    )
                )
            }
        }
    }
}

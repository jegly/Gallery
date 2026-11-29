package com.gal.ui.screens.viewer

import android.content.ContentUris
import android.content.Intent
import android.view.WindowManager
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.gal.data.repository.MediaRepository
import com.gal.ui.screens.editor.EditActivity
import androidx.compose.ui.platform.LocalView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gal.BuildConfig
import com.gal.security.SignatureVerifier
import com.gal.ui.screens.settings.SettingsViewModel
import com.gal.ui.theme.GalTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Opens a photo or video handed to Gal by another app (ACTION_VIEW), e.g. the Files app or a
 * camera's "open last photo" button.
 *
 * Like Google Photos, the item is opened in Gal's real viewer, with the whole library
 * swipeable around it, not in a one-off preview. If the item is already in the library it is
 * opened in place; if it is a new image it is imported into Pictures/Gal first.
 *
 * This is a separate activity on purpose: standard launch mode and an empty task affinity mean
 * it opens next to the caller, never inside Gal's singleTask main task, so Back finishes it
 * and returns to the app that opened the photo.
 *
 * Cases that must not expose the library fall back to the single-item [IntentViewerScreen]:
 * biometric lock enabled, no full media permission, or a video that isn't in the library.
 */
@HiltViewModel
class ExternalViewerViewModel @Inject constructor(
    private val repository: MediaRepository,
) : ViewModel() {
    /** Library id to open, or null to use the single-item fallback viewer. */
    suspend fun resolve(uri: Uri, mimeType: String?): Long? {
        repository.findInLibrary(uri)?.let { return it }
        if (mimeType?.startsWith("image/") != true) return null
        val imported = repository.importOne(uri) ?: return null
        return runCatching { ContentUris.parseId(imported) }.getOrNull()
    }
}

@AndroidEntryPoint
class ExternalViewerActivity : FragmentActivity() {

    @Inject lateinit var signatureVerifier: SignatureVerifier
    private val settingsViewModel: SettingsViewModel by viewModels()
    private val externalViewModel: ExternalViewerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!BuildConfig.DEBUG && !signatureVerifier.isSignedByTrustedCert(this)) {
            finish()
            return
        }

        val uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data
        if (uri == null) {
            finish()
            return
        }

        enableEdgeToEdge()

        setContent {
            val settings by settingsViewModel.state.collectAsStateWithLifecycle()
            val view = LocalView.current

            // Tapjacking protection, same as the main app.
            DisposableEffect(settings.filterTouches) {
                view.filterTouchesWhenObscured = settings.filterTouches
                onDispose { view.filterTouchesWhenObscured = false }
            }

            // Screenshot blocking follows the user's setting, same as the main app.
            DisposableEffect(settings.blockScreenshots) {
                if (settings.blockScreenshots) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                onDispose { if (settings.blockScreenshots) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
            }

            // null = still resolving, -1 = fall back to the single-item viewer, else library id.
            var target by remember { mutableStateOf<Long?>(null) }
            LaunchedEffect(settings.isLoaded) {
                if (!settings.isLoaded) return@LaunchedEffect
                val hasFullAccess = ContextCompat.checkSelfPermission(
                    this@ExternalViewerActivity, Manifest.permission.READ_MEDIA_IMAGES,
                ) == PackageManager.PERMISSION_GRANTED
                target = if (settings.biometricLock || !hasFullAccess) {
                    -1L
                } else {
                    externalViewModel.resolve(uri, contentResolver.getType(uri)) ?: -1L
                }
            }

            GalTheme(
                themeMode        = settings.themeMode,
                catppuccinAccent = settings.catppuccinAccent,
                draculaAccent    = settings.draculaAccent,
                ptyxisPalette    = settings.ptyxisPalette,
                appFont          = settings.appFont,
            ) {
                when (val t = target) {
                    null -> Box(Modifier.fillMaxSize().background(Color.Black))
                    -1L -> IntentViewerScreen(uri = uri, onBack = { finish() })
                    else -> {
                        val navController = rememberNavController()
                        NavHost(navController = navController, startDestination = "viewer/$t/timeline") {
                            composable(
                                "viewer/{mediaId}/{source}",
                                arguments = listOf(
                                    navArgument("mediaId") { type = NavType.LongType },
                                    navArgument("source") { type = NavType.StringType },
                                ),
                            ) {
                                MediaViewerScreen(
                                    onBack = { finish() },
                                    onEdit = { media -> EditActivity.launch(this@ExternalViewerActivity, media.uri) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

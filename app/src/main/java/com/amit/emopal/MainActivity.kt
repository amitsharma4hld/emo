package com.amit.emopal

import com.amit.emopal.data.account.AccountRepository
import com.amit.emopal.data.account.registerNetworkRegain
import com.amit.emopal.presentation.account.AccountGate
import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import com.amit.emopal.core.isCoverScreen
import com.amit.emopal.notification.NotificationLink
import com.amit.emopal.presentation.cabinmembers.CabinMembersRoute
import com.amit.emopal.presentation.home.CoverHomeRoute
import com.amit.emopal.presentation.home.HomeRoute
import com.amit.emopal.presentation.memory.MemoryRoute
import com.amit.emopal.presentation.settings.SettingsRoute
import com.amit.emopal.presentation.theme.EmoPalTheme
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.amit.emopal.domain.ports.Entitlements
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var entitlements: Entitlements
    @Inject lateinit var accountRepository: AccountRepository
    private var unregisterNetwork: (() -> Unit)? = null

    /** Set from [onNewIntent] too, so a notification tap reaches a still-alive instance the same
     *  way a cold start does — see [com.amit.emopal.service.ProactiveNudgeWorker]. */
    private var pendingOpener = mutableStateOf<String?>(null)

    /** A notification tap's destination; applied once the account gate lets the app content show. */
    private var pendingLink = mutableStateOf<NotificationLink?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // On every resume, then every 6 h while resumed (a long drive keeps the app in front).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    entitlements.refresh()
                    accountRepository.refresh()
                    delay(ENTITLEMENT_REFRESH_INTERVAL_MS)
                }
            }
        }
        pendingOpener.value = intent.getStringExtra(EXTRA_OPENER)
        pendingLink.value = NotificationLink.fromExtras(intent.getStringExtra(EXTRA_OPEN), intent.getStringExtra(EXTRA_LINK))
        com.amit.emopal.data.vehicle.DebugDriveOverride.set(intent.getStringExtra(EXTRA_DRIVE))
        setContent {
            EmoPalTheme {
                AccountGate {
                    // There's no more "tap to enter Drive Mode" gate to hang a permission request off
                    // of — the wake word, the cabin camera, and driving-aware behaviour are all live
                    // the moment this screen opens, so all four get asked for here, once, up front.
                    val permissions = buildList {
                        add(Manifest.permission.RECORD_AUDIO)
                        add(Manifest.permission.CAMERA)
                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            add(Manifest.permission.BLUETOOTH_CONNECT)
                        }
                    }
                    val launcher = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestMultiplePermissions()
                    ) { /* No follow-up: each port degrades on its own if its permission is missing. */ }
                    LaunchedEffect(Unit) { launcher.launch(permissions.toTypedArray()) }

                    // A folded Flip's cover screen is ~2.6cm square — no room for the full layout, so
                    // it gets its own minimal screen. Recomposes automatically on fold/unfold since
                    // "screenSize" is a handled config change (see the manifest).
                    val configuration = LocalConfiguration.current
                    val isCoverScreen = configuration.isCoverScreen()

                    val opener by pendingOpener
                    // The Z Flip's cover screen has no room for a second screen either, so settings
                    // is only ever reachable from the full layout.
                    var showSettings by remember { mutableStateOf(false) }
                    var showMemory by remember { mutableStateOf(false) }
                    var showCabinMembers by remember { mutableStateOf(false) }
                    var showUsage by remember { mutableStateOf(false) }
                    var showPlans by remember { mutableStateOf(false) }
                    val link by pendingLink
                    LaunchedEffect(link) {
                        val target = link ?: return@LaunchedEffect
                        showPlans = target == NotificationLink.PLANS
                        showSettings = target == NotificationLink.SETTINGS
                        showCabinMembers = target == NotificationLink.CABIN_MEMBERS
                        pendingLink.value = null
                        intent.removeExtra(EXTRA_OPEN)
                        intent.removeExtra(EXTRA_LINK)
                    }
                    when {
                        isCoverScreen -> CoverHomeRoute()
                        showPlans -> com.amit.emopal.presentation.plans.PlansRoute(onBack = { showPlans = false })
                        showMemory -> MemoryRoute(onBack = { showMemory = false })
                        showCabinMembers -> CabinMembersRoute(
                            onOpenPlans = { showPlans = true },
                            onBack = { showCabinMembers = false }
                        )
                        showUsage -> com.amit.emopal.presentation.usage.UsageRoute(onBack = { showUsage = false })
                        showSettings -> SettingsRoute(
                            onBack = { showSettings = false },
                            onOpenMemory = { showMemory = true },
                            onOpenCabinMembers = { showCabinMembers = true },
                            onOpenUsage = { showUsage = true },
                            onOpenPlans = { showPlans = true }
                        )
                        else -> HomeRoute(
                            externalOpener = opener,
                            onExternalOpenerConsumed = { pendingOpener.value = null },
                            onOpenSettings = { showSettings = true },
                            onOpenPlans = { showPlans = true }
                        )
                    }
                }
                }
        }
    }

    override fun onStart() {
        super.onStart()
        unregisterNetwork = registerNetworkRegain(this) {
            lifecycleScope.launch { accountRepository.refresh() }
        }
    }

    override fun onStop() {
        unregisterNetwork?.invoke()
        unregisterNetwork = null
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        com.amit.emopal.data.vehicle.DebugDriveOverride.set(intent.getStringExtra(EXTRA_DRIVE))
        android.util.Log.d("MainActivity", "onNewIntent opener=${intent.getStringExtra(EXTRA_OPENER)} drive=${intent.getStringExtra(EXTRA_DRIVE)}")
        pendingOpener.value = intent.getStringExtra(EXTRA_OPENER)
        pendingLink.value = NotificationLink.fromExtras(intent.getStringExtra(EXTRA_OPEN), intent.getStringExtra(EXTRA_LINK))
    }

    companion object {
        const val EXTRA_OPENER = "opener"
        /** A notification tap: one of plans | settings | cabin_members; anything else is ignored. */
        const val EXTRA_OPEN = "open"
        /** The data key of a push the system showed itself while the app was in the background. */
        const val EXTRA_LINK = "link"
        /** Debug builds: "moving" / "parked" / "real" — see DebugDriveOverride. */
        const val EXTRA_DRIVE = "drive"
        const val ENTITLEMENT_REFRESH_INTERVAL_MS = 6 * 60 * 60 * 1000L
    }
}

package com.mihomo.tproxy

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sign
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.mihomo.tproxy.ui.AddProfileDialog
import com.mihomo.tproxy.ui.AppsScreen
import com.mihomo.tproxy.ui.CloudLoginDialog
import com.mihomo.tproxy.ui.ConnectionsScreen
import com.mihomo.tproxy.ui.DiagnosticsScreen
import com.mihomo.tproxy.ui.DisclaimerScreen
import com.mihomo.tproxy.ui.ExpressiveLoadingIndicator
import com.mihomo.tproxy.ui.FlClashShadowStyle
import com.mihomo.tproxy.ui.HomeScreen
import com.mihomo.tproxy.ui.LocalFlClashColors
import com.mihomo.tproxy.ui.LogsScreen
import com.mihomo.tproxy.ui.ProfileEditorScreen
import com.mihomo.tproxy.ui.RulesScreen
import com.mihomo.tproxy.ui.NodesScreen
import com.mihomo.tproxy.ui.SettingsScreen
import com.mihomo.tproxy.ui.SubsScreen
import com.mihomo.tproxy.ui.TestScreen
import com.mihomo.tproxy.ui.TunClashTheme
import com.mihomo.tproxy.ui.expressivePressScale
import com.mihomo.tproxy.ui.flClashShadow
import com.mihomo.tproxy.vm.AppViewModelFactory
import com.mihomo.tproxy.vm.ConnectionsViewModel
import com.mihomo.tproxy.vm.HomeViewModel
import com.mihomo.tproxy.vm.LogsViewModel
import com.mihomo.tproxy.vm.RulesViewModel
import com.mihomo.tproxy.vm.NodesViewModel
import com.mihomo.tproxy.vm.SettingsViewModel
import com.mihomo.tproxy.vm.SubsViewModel
import com.mihomo.tproxy.vm.TestViewModel

object Routes {
    const val HOME = "home"
    const val NODES = "nodes"
    const val SUBS = "subs"
    const val SETTINGS = "settings"
    const val LOGS = "logs"
    const val APPS = "apps"
    const val TEST = "test"
    const val CONNECTIONS = "connections"
    const val DIAGNOSTICS = "diagnostics"
    const val RULES = "rules"
    const val DISCLAIMER = "disclaimer"
    const val PROFILE_EDITOR = "profile_editor/{id}/{edit}"

    fun profileEditor(id: String, edit: Boolean): String = "profile_editor/$id/$edit"

    val topLevel = listOf(HOME, NODES, SUBS, SETTINGS)
}

class MainActivity : ComponentActivity() {
    private val pendingProfileUrl = mutableStateOf("")
    private val pendingOpenAdd = mutableStateOf(false)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingProfileUrl.value = intent.getStringExtra(AutomationContract.EXTRA_PENDING_PROFILE_URL).orEmpty()
        if (intent.getBooleanExtra(QuickTileService.EXTRA_OPEN_ADD_PROFILE, false)) {
            pendingOpenAdd.value = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        val factory = AppViewModelFactory(appContainer)
        pendingProfileUrl.value = intent?.getStringExtra(AutomationContract.EXTRA_PENDING_PROFILE_URL).orEmpty()
        pendingOpenAdd.value = intent?.getBooleanExtra(QuickTileService.EXTRA_OPEN_ADD_PROFILE, false) == true
        setContent {
            AppRoot(
                factory = factory,
                initialScreen = intent?.getStringExtra("screen") ?: "",
                pendingProfileUrl = pendingProfileUrl,
                onPendingProfileConsumed = { pendingProfileUrl.value = "" },
                pendingOpenAdd = pendingOpenAdd,
                onPendingOpenAddConsumed = { pendingOpenAdd.value = false }
            )
        }
    }
}

@Composable
fun AppRoot(
    factory: AppViewModelFactory,
    initialScreen: String = "",
    pendingProfileUrl: androidx.compose.runtime.State<String> = mutableStateOf(""),
    onPendingProfileConsumed: () -> Unit = {},
    pendingOpenAdd: androidx.compose.runtime.State<Boolean> = mutableStateOf(false),
    onPendingOpenAddConsumed: () -> Unit = {}
) {
    val homeVm: HomeViewModel = viewModel(factory = factory)
    val nodesVm: NodesViewModel = viewModel(factory = factory)
    val subsVm: SubsViewModel = viewModel(factory = factory)
    val settingsVm: SettingsViewModel = viewModel(factory = factory)
    val logsVm: LogsViewModel = viewModel(factory = factory)
    val testVm: TestViewModel = viewModel(factory = factory)
    val connectionsVm: ConnectionsViewModel = viewModel(factory = factory)
    val rulesVm: RulesViewModel = viewModel(factory = factory)

    val coreState by homeVm.coreState.collectAsStateWithLifecycle()
    val settings by homeVm.settings.collectAsStateWithLifecycle()
    val profiles by homeVm.profiles.collectAsStateWithLifecycle()
    val cloudState by homeVm.cloudState.collectAsStateWithLifecycle()

    val systemDark = isSystemInDarkTheme()
    val dark = when (settings.themeMode) {
        "dark" -> true
        "light" -> false
        else -> systemDark
    }

    val activity = LocalContext.current as? ComponentActivity
    LaunchedEffect(dark) {
        activity?.enableEdgeToEdge(
            statusBarStyle = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        )
    }

    TunClashTheme(darkTheme = dark, dynamicColor = settings.dynamicColor) {
        LifecycleStartEffect(homeVm) {
            homeVm.setForeground(true)
            onStopOrDispose { homeVm.setForeground(false) }
        }

        val navController = rememberNavController()
        val backStack by navController.currentBackStackEntryAsState()
        val currentRoute = backStack?.destination?.route ?: Routes.HOME

        var showAdd by remember { mutableStateOf(false) }
        var showQuickCloudLogin by remember { mutableStateOf(false) }
        LaunchedEffect(pendingProfileUrl.value) {
            if (pendingProfileUrl.value.isNotBlank()) showAdd = true
        }
        LaunchedEffect(pendingOpenAdd.value) {
            if (pendingOpenAdd.value) {
                showAdd = true
                onPendingOpenAddConsumed()
            }
        }
        LaunchedEffect(homeVm) {
            homeVm.addProfileRequests.collect {
                showAdd = true
            }
        }
        var firstRunHandled by rememberSaveable { mutableStateOf(false) }
        var notifPrompted by rememberSaveable { mutableStateOf(false) }
        val snackbar = remember { SnackbarHostState() }

        val ctx = LocalContext.current
        val vpnConsentLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            homeVm.onVpnConsentResult(result.resultCode == Activity.RESULT_OK)
        }
        LaunchedEffect(homeVm) {
            homeVm.vpnConsentRequests.collect { intent ->
                runCatching { vpnConsentLauncher.launch(intent) }
                    .onFailure { homeVm.onVpnConsentResult(false) }
            }
        }
        val notifPermLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) HandoffNotifier.ensureChannel(ctx)
        }

        val handoffEnabled = settings.notifyNetworkSwitch || settings.overlayNetworkSwitch
        LaunchedEffect(coreState.ready, handoffEnabled) {
            if (coreState.ready && handoffEnabled && !notifPrompted &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !HandoffNotifier.hasPermission(ctx)
            ) {
                notifPrompted = true
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else if (HandoffNotifier.hasPermission(ctx)) {
                HandoffNotifier.ensureChannel(ctx)
            }
        }

        fun switchTab(route: String) {
            navController.navigate(route) {
                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }

        LaunchedEffect(initialScreen) {
            when (initialScreen) {
                "test" -> navController.navigate(Routes.TEST)
                "nodes" -> switchTab(Routes.NODES)
                "subs" -> switchTab(Routes.SUBS)
                "settings" -> switchTab(Routes.SETTINGS)
                "logs" -> navController.navigate(Routes.LOGS)
                "apps" -> navController.navigate(Routes.APPS)
                "connections" -> navController.navigate(Routes.CONNECTIONS)
                "diagnostics" -> navController.navigate(Routes.DIAGNOSTICS)
                "rules" -> navController.navigate(Routes.RULES)
            }
        }

        LaunchedEffect(coreState.ready, profiles.size, cloudState.loggedIn, cloudState.syncing) {
            if (coreState.ready && coreState.canRun && !firstRunHandled && profiles.isEmpty() && !cloudState.loggedIn && !cloudState.syncing) {
                firstRunHandled = true
                showAdd = true
            }
        }

        LaunchedEffect(homeVm) {
            homeVm.messages.collect { msg ->
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(msg, duration = SnackbarDuration.Short)
            }
        }

        val showBottomBar = currentRoute in Routes.topLevel
        val activeTab = Routes.topLevel.indexOf(currentRoute).coerceAtLeast(0)

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface
        ) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.statusBars)
                ) {
                    val tabEnterSpring = spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 0.88f, stiffness = 460f)
                    val subEnterSpring = spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 0.86f, stiffness = 420f)

                    Box(Modifier.fillMaxSize()) {
                        NavHost(
                            navController = navController,
                            startDestination = Routes.HOME,
                            enterTransition = {
                                val from = Routes.topLevel.indexOf(initialState.destination.route)
                                val to = Routes.topLevel.indexOf(targetState.destination.route)
                                if (from >= 0 && to >= 0 && from != to) {
                                    val dir = if (to > from) 1 else -1
                                    slideInHorizontally(tabEnterSpring) { (it * 0.08f * dir).toInt() } +
                                        fadeIn(tween(240, easing = FastOutSlowInEasing))
                                } else {
                                    fadeIn(tween(220, easing = FastOutSlowInEasing))
                                }
                            },
                            exitTransition = {
                                val from = Routes.topLevel.indexOf(initialState.destination.route)
                                val to = Routes.topLevel.indexOf(targetState.destination.route)
                                if (from >= 0 && to >= 0 && from != to) {
                                    val dir = if (to > from) 1 else -1
                                    slideOutHorizontally(tabEnterSpring) { (-it * 0.06f * dir).toInt() } +
                                        fadeOut(tween(170, easing = FastOutLinearInEasing))
                                } else {
                                    fadeOut(tween(160, easing = FastOutLinearInEasing))
                                }
                            },
                            popEnterTransition = {
                                val from = Routes.topLevel.indexOf(initialState.destination.route)
                                val to = Routes.topLevel.indexOf(targetState.destination.route)
                                if (from >= 0 && to >= 0 && from != to) {
                                    val dir = if (to > from) 1 else -1
                                    slideInHorizontally(tabEnterSpring) { (it * 0.08f * dir).toInt() } +
                                        fadeIn(tween(240, easing = FastOutSlowInEasing))
                                } else {
                                    slideInHorizontally(subEnterSpring) { -(it * 0.12f).toInt() } +
                                        fadeIn(tween(220, easing = FastOutSlowInEasing))
                                }
                            },
                            popExitTransition = {
                                val from = Routes.topLevel.indexOf(initialState.destination.route)
                                val to = Routes.topLevel.indexOf(targetState.destination.route)
                                if (from >= 0 && to >= 0 && from != to) {
                                    val dir = if (to > from) 1 else -1
                                    slideOutHorizontally(tabEnterSpring) { (-it * 0.06f * dir).toInt() } +
                                        fadeOut(tween(170, easing = FastOutLinearInEasing))
                                } else {
                                    slideOutHorizontally(subEnterSpring) { (it * 0.25f).toInt() } +
                                        fadeOut(tween(180, easing = FastOutLinearInEasing))
                                }
                            }
                        ) {
                            composable(Routes.HOME) {
                                HomeScreen(
                                    vm = homeVm,
                                    onOpenNodes = { switchTab(Routes.NODES) },
                                    onOpenLogs = { navController.navigate(Routes.LOGS) },
                                    onOpenTest = { navController.navigate(Routes.TEST) },
                                    onOpenConnections = { navController.navigate(Routes.CONNECTIONS) },
                                    onOpenApps = { navController.navigate(Routes.APPS) },
                                    onOpenImportProfile = { showAdd = true }
                                )
                            }
                            composable(Routes.NODES) {
                                NodesScreen(vm = nodesVm)
                            }
                            composable(Routes.SUBS) {
                                SubsScreen(
                                    vm = subsVm,
                                    onAddClick = { showAdd = true },
                                    onViewProfile = { id -> navController.navigate(Routes.profileEditor(id, edit = false)) },
                                    onEditProfile = { id -> navController.navigate(Routes.profileEditor(id, edit = true)) }
                                )
                            }
                            composable(
                                route = Routes.PROFILE_EDITOR,
                                enterTransition = { slideInHorizontally(subEnterSpring) { (it * 0.24f).toInt() } + fadeIn(tween(220, easing = FastOutSlowInEasing)) },
                                exitTransition = { slideOutHorizontally(subEnterSpring) { -(it * 0.08f).toInt() } + fadeOut(tween(160)) },
                                popEnterTransition = { slideInHorizontally(subEnterSpring) { -(it * 0.12f).toInt() } + fadeIn(tween(220)) },
                                popExitTransition = { slideOutHorizontally(subEnterSpring) { (it * 0.25f).toInt() } + fadeOut(tween(180)) }
                            ) { entry ->
                                val pid = entry.arguments?.getString("id").orEmpty()
                                val edit = entry.arguments?.getString("edit") == "true"
                                ProfileEditorScreen(
                                    vm = subsVm,
                                    profileId = pid,
                                    startEditing = edit,
                                    onBack = { navController.popBackStack() }
                                )
                            }
                            composable(Routes.SETTINGS) {
                                SettingsScreen(
                                    vm = settingsVm,
                                    onOpenApps = { navController.navigate(Routes.APPS) },
                                    onOpenLogs = { navController.navigate(Routes.LOGS) },
                                    onOpenConnections = { navController.navigate(Routes.CONNECTIONS) },
                                    onOpenDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) },
                                    onOpenRules = { navController.navigate(Routes.RULES) },
                                    onOpenDisclaimer = { navController.navigate(Routes.DISCLAIMER) }
                                )
                            }
                            composable(
                                route = Routes.CONNECTIONS,
                                enterTransition = { slideInHorizontally(subEnterSpring) { (it * 0.24f).toInt() } + fadeIn(tween(220, easing = FastOutSlowInEasing)) },
                                exitTransition = { slideOutHorizontally(subEnterSpring) { -(it * 0.08f).toInt() } + fadeOut(tween(160)) },
                                popEnterTransition = { slideInHorizontally(subEnterSpring) { -(it * 0.12f).toInt() } + fadeIn(tween(220)) },
                                popExitTransition = { slideOutHorizontally(subEnterSpring) { (it * 0.25f).toInt() } + fadeOut(tween(180)) }
                            ) {
                                ConnectionsScreen(vm = connectionsVm, onBack = { navController.popBackStack() }, onOpenRules = { navController.navigate(Routes.RULES) })
                            }
                            composable(
                                route = Routes.LOGS,
                                enterTransition = { slideInHorizontally(subEnterSpring) { (it * 0.24f).toInt() } + fadeIn(tween(220, easing = FastOutSlowInEasing)) },
                                exitTransition = { slideOutHorizontally(subEnterSpring) { -(it * 0.08f).toInt() } + fadeOut(tween(160)) },
                                popEnterTransition = { slideInHorizontally(subEnterSpring) { -(it * 0.12f).toInt() } + fadeIn(tween(220)) },
                                popExitTransition = { slideOutHorizontally(subEnterSpring) { (it * 0.25f).toInt() } + fadeOut(tween(180)) }
                            ) {
                                LogsScreen(vm = logsVm, onBack = { navController.popBackStack() })
                            }
                            composable(
                                route = Routes.APPS,
                                enterTransition = { slideInHorizontally(subEnterSpring) { (it * 0.24f).toInt() } + fadeIn(tween(220, easing = FastOutSlowInEasing)) },
                                exitTransition = { slideOutHorizontally(subEnterSpring) { -(it * 0.08f).toInt() } + fadeOut(tween(160)) },
                                popEnterTransition = { slideInHorizontally(subEnterSpring) { -(it * 0.12f).toInt() } + fadeIn(tween(220)) },
                                popExitTransition = { slideOutHorizontally(subEnterSpring) { (it * 0.25f).toInt() } + fadeOut(tween(180)) }
                            ) {
                                AppsScreen(vm = settingsVm, onBack = { navController.popBackStack() })
                            }
                            composable(
                                route = Routes.RULES,
                                enterTransition = { slideInHorizontally(subEnterSpring) { (it * 0.24f).toInt() } + fadeIn(tween(220, easing = FastOutSlowInEasing)) },
                                exitTransition = { slideOutHorizontally(subEnterSpring) { -(it * 0.08f).toInt() } + fadeOut(tween(160)) },
                                popEnterTransition = { slideInHorizontally(subEnterSpring) { -(it * 0.12f).toInt() } + fadeIn(tween(220)) },
                                popExitTransition = { slideOutHorizontally(subEnterSpring) { (it * 0.25f).toInt() } + fadeOut(tween(180)) }
                            ) {
                                RulesScreen(vm = rulesVm, onBack = { navController.popBackStack() })
                            }
                            composable(
                                route = Routes.DIAGNOSTICS,
                                enterTransition = { slideInHorizontally(subEnterSpring) { (it * 0.24f).toInt() } + fadeIn(tween(220, easing = FastOutSlowInEasing)) },
                                exitTransition = { slideOutHorizontally(subEnterSpring) { -(it * 0.08f).toInt() } + fadeOut(tween(160)) },
                                popEnterTransition = { slideInHorizontally(subEnterSpring) { -(it * 0.12f).toInt() } + fadeIn(tween(220)) },
                                popExitTransition = { slideOutHorizontally(subEnterSpring) { (it * 0.25f).toInt() } + fadeOut(tween(180)) }
                            ) {
                                DiagnosticsScreen(vm = settingsVm, onBack = { navController.popBackStack() })
                            }
                            composable(
                                route = Routes.TEST,
                                enterTransition = { slideInHorizontally(subEnterSpring) { (it * 0.24f).toInt() } + fadeIn(tween(220, easing = FastOutSlowInEasing)) },
                                exitTransition = { slideOutHorizontally(subEnterSpring) { -(it * 0.08f).toInt() } + fadeOut(tween(160)) },
                                popEnterTransition = { slideInHorizontally(subEnterSpring) { -(it * 0.12f).toInt() } + fadeIn(tween(220)) },
                                popExitTransition = { slideOutHorizontally(subEnterSpring) { (it * 0.25f).toInt() } + fadeOut(tween(180)) }
                            ) {
                                TestScreen(vm = testVm, onBack = { navController.popBackStack() })
                            }
                            composable(
                                route = Routes.DISCLAIMER,
                                enterTransition = { slideInHorizontally(subEnterSpring) { (it * 0.24f).toInt() } + fadeIn(tween(220, easing = FastOutSlowInEasing)) },
                                exitTransition = { slideOutHorizontally(subEnterSpring) { -(it * 0.08f).toInt() } + fadeOut(tween(160)) },
                                popEnterTransition = { slideInHorizontally(subEnterSpring) { -(it * 0.12f).toInt() } + fadeIn(tween(220)) },
                                popExitTransition = { slideOutHorizontally(subEnterSpring) { (it * 0.25f).toInt() } + fadeOut(tween(180)) }
                            ) {
                                DisclaimerScreen(onBack = { navController.popBackStack() })
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = showBottomBar,
                        modifier = Modifier.align(Alignment.BottomCenter),
                        enter = slideInVertically(subEnterSpring) { it } + fadeIn(tween(200)),
                        exit = slideOutVertically(subEnterSpring) { it } + fadeOut(tween(150))
                    ) {
                        ExpressiveNavBar(activeTab) { idx -> switchTab(Routes.topLevel[idx]) }
                    }
                }

                if (coreState.installing != null) {
                    InstallingOverlay(coreState.installing!!)
                }

                SnackbarHost(
                    hostState = snackbar,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = if (showBottomBar) 96.dp else 24.dp)
                ) { data ->
                    Snackbar(
                        snackbarData = data,
                        shape = RoundedCornerShape(18.dp),
                        containerColor = MaterialTheme.colorScheme.inverseSurface,
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface
                    )
                }

                if (showAdd) {
                    AddProfileDialog(
                        vm = subsVm,
                        initialText = pendingProfileUrl.value,
                        onCloudLoginClick = if (!cloudState.loggedIn) {
                            { showQuickCloudLogin = true }
                        } else null,
                        onDismiss = {
                            showAdd = false
                            onPendingProfileConsumed()
                        }
                    )
                }

                if (showQuickCloudLogin) {
                    CloudLoginDialog(
                        initialServerUrl = cloudState.serverUrl,
                        syncing = cloudState.syncing,
                        onDismiss = { showQuickCloudLogin = false },
                        onSubmit = { url, user, pass ->
                            subsVm.cloudLogin(url, user, pass) { ok, _ ->
                                if (ok) showQuickCloudLogin = false
                            }
                        }
                    )
                }
            }
        }
    }
}

private data class NavTabSpec(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private fun dockRubberBand(overshoot: Float, limit: Float): Float {
    if (limit <= 0f || overshoot == 0f) return 0f
    val pull = 1f - 1f / (abs(overshoot) * 0.55f / limit + 1f)
    return limit * pull * sign(overshoot)
}

private fun dockSaturate(value: Float): Float =
    1f - 2f / (exp(2f * value.coerceIn(-8f, 8f)) + 1f)

/**
 * 1:1 port of FlClash / prism_ui FloatingNavigationBar (NavigationDock):
 * - Floating translucent liquid-glass pill dock with layered soft drop shadows
 * - Unclipped floating lens capsule that lifts smoothly past the bar rim, magnifies, and wobbles like jelly
 * - Inverse-clipped base layer (ClipOp.Difference) + forward-clipped lens layer (ClipOp.Intersect) for zero ghosting
 * - Conflict-free raw gesture handling: instant press swell, silky drag tracking, fling prediction, and rubber-band overdrag
 */
@Composable
fun ExpressiveNavBar(tab: Int, onSelect: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val fl = LocalFlClashColors.current
    val isDark = fl.isDark
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val tabs = remember {
        listOf(
            NavTabSpec("首页", Icons.Rounded.Home, Icons.Outlined.Home),
            NavTabSpec("节点", Icons.Rounded.Dns, Icons.Outlined.Dns),
            NavTabSpec("订阅", Icons.Rounded.CloudDownload, Icons.Outlined.CloudDownload),
            NavTabSpec("设置", Icons.Rounded.Settings, Icons.Outlined.Settings)
        )
    }

    val currentTab by rememberUpdatedState(tab.coerceIn(0, tabs.lastIndex))
    val currentOnSelect by rememberUpdatedState(onSelect)

    val lensPos = remember { Animatable(currentTab.toFloat()) }
    val lift = remember { Animatable(0f) }
    val swell = remember { Animatable(0f) }
    val stretchX = remember { Animatable(0f) }
    val jelly = remember { Animatable(0f) }
    val touchGlow = remember { Animatable(0f) }
    var glowCenter by remember { mutableStateOf(Offset.Zero) }
    var pointerActive by remember { mutableStateOf(false) }

    val lensJob = remember { mutableStateOf<Job?>(null) }
    val liftJob = remember { mutableStateOf<Job?>(null) }
    val jellyJob = remember { mutableStateOf<Job?>(null) }
    val swellJob = remember { mutableStateOf<Job?>(null) }
    val stretchJob = remember { mutableStateOf<Job?>(null) }
    val glowJob = remember { mutableStateOf<Job?>(null) }

    fun animateJellyTo(target: Float, damping: Float = 0.44f, stiffness: Float = 180f) {
        if (abs(target - jelly.targetValue) < 0.008f) return
        jellyJob.value?.cancel()
        jellyJob.value = scope.launch {
            jelly.animateTo(
                targetValue = target.coerceIn(-0.14f, 0.20f),
                animationSpec = spring(dampingRatio = damping, stiffness = stiffness)
            )
        }
    }

    // Keep lens synced when selected tab changes externally (e.g. clicking Active Node card on Home)
    LaunchedEffect(tab) {
        if (!pointerActive && abs(lensPos.targetValue - currentTab.toFloat()) > 0.01f) {
            val delta = abs(currentTab.toFloat() - lensPos.value)
            lensJob.value?.cancel()
            lensJob.value = scope.launch {
                lensPos.animateTo(
                    targetValue = currentTab.toFloat(),
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f)
                )
            }
            if (delta >= 0.5f) {
                jellyJob.value?.cancel()
                jellyJob.value = scope.launch {
                    jelly.animateTo(
                        targetValue = (0.12f * delta.coerceAtMost(1.5f)).coerceAtMost(0.16f),
                        animationSpec = tween(95)
                    )
                    jelly.animateTo(0f, spring(dampingRatio = 0.46f, stiffness = 200f))
                }
            }
        }
    }

    val dockBg = if (isDark) Color(0xEB1E222B) else Color(0xF5FFFFFF)
    val dockBorder = remember(isDark) {
        Brush.verticalGradient(
            if (isDark) {
                listOf(Color(0x45FFFFFF), Color(0x14FFFFFF), Color(0x30000000))
            } else {
                listOf(Color(0xFFFFFFFF), Color(0x40FFFFFF), Color(0x16000000))
            }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 21.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        val barScale = 1f + 0.028f * swell.value
        // Unclipped outer dock container so lifted lens can gracefully swell past the 62dp rim
        Box(
            modifier = Modifier
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .height(62.dp)
                .graphicsLayer {
                    scaleX = barScale * (1f + abs(stretchX.value) * 0.0018f)
                    scaleY = barScale
                    translationX = stretchX.value
                }
        ) {
            // Layer 0: Clipped liquid-glass bar backdrop + multi-layer dock drop shadow + touch spotlight
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .flClashShadow(cornerRadius = 31.dp, style = FlClashShadowStyle.DOCK, isDark = isDark)
                    .clip(CircleShape)
                    .background(dockBg)
                    .border(width = 1.dp, brush = dockBorder, shape = CircleShape)
            ) {
                val glowAlpha = (if (isDark) 0.11f else 0.09f) * touchGlow.value * touchGlow.value
                if (glowAlpha > 0.002f) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val glowColor = if (isDark) Color.White else cs.primary
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(glowColor.copy(alpha = glowAlpha), Color.Transparent),
                                center = glowCenter,
                                radius = size.height * 1.15f
                            ),
                            radius = size.height * 1.15f,
                            center = glowCenter
                        )
                    }
                }
            }

            // Layer 1: Unclipped interactive track, dynamic floating lens, and dual-clipped tab items
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            ) {
                val innerWidthPx = with(density) { maxWidth.toPx() }
                val innerHeightPx = with(density) { maxHeight.toPx() }
                val slotPx = if (tabs.isNotEmpty()) innerWidthPx / tabs.size else 1f
                val maxOverdragPx = with(density) { 14.dp.toPx() }
                val touchSlop = with(density) { 8.dp.toPx() }
                val liftExpandPx = with(density) { 6.dp.toPx() }

                val lensLift = lift.value.coerceIn(0f, 1.1f)
                val j = jelly.value
                val baseW = slotPx + liftExpandPx * 2f * lensLift
                val baseH = innerHeightPx + liftExpandPx * 2f * lensLift
                val lensW = (baseW * (1f + j)).coerceAtLeast(slotPx * 0.74f)
                val lensH = (baseH * (1f - j * 1.1f)).coerceAtLeast(innerHeightPx * 0.74f)
                val lensCx = (lensPos.value + 0.5f) * slotPx
                val lensCy = innerHeightPx * 0.5f
                val lensRect = Rect(
                    left = lensCx - lensW * 0.5f,
                    top = lensCy - lensH * 0.5f,
                    right = lensCx + lensW * 0.5f,
                    bottom = lensCy + lensH * 0.5f
                )
                val lensPath = remember(lensRect.left, lensRect.top, lensRect.right, lensRect.bottom) {
                    Path().apply {
                        val cr = lensRect.height * 0.5f
                        addRoundRect(RoundRect(lensRect, CornerRadius(cr, cr)))
                    }
                }

                val gestureModifier = Modifier.pointerInput(tabs.size, slotPx, innerWidthPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startX = down.position.x
                        var dragged = false
                        var activeIdx = (startX / slotPx).toInt().coerceIn(0, tabs.lastIndex)
                        var prevX = startX
                        var prevTime = down.uptimeMillis
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        glowCenter = Offset(down.position.x + with(density) { 4.dp.toPx() }, down.position.y + with(density) { 4.dp.toPx() })
                        pointerActive = true

                        swellJob.value?.cancel()
                        swellJob.value = scope.launch {
                            swell.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 340f))
                        }
                        liftJob.value?.cancel()
                        liftJob.value = scope.launch {
                            lift.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 520f))
                        }
                        glowJob.value?.cancel()
                        glowJob.value = scope.launch {
                            touchGlow.animateTo(1f, spring(dampingRatio = 1f, stiffness = 900f))
                        }
                        lensJob.value?.cancel()
                        lensJob.value = scope.launch {
                            lensPos.animateTo(activeIdx.toFloat(), spring(dampingRatio = 0.80f, stiffness = 480f))
                        }
                        if (activeIdx != currentTab) {
                            animateJellyTo(0.12f, damping = 0.48f, stiffness = 240f)
                        }

                        var committed = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                committed = true
                                change.consume()
                                break
                            }
                            val now = change.uptimeMillis
                            val dx = change.position.x - prevX
                            val dtSec = ((now - prevTime).coerceAtLeast(1L)) / 1000f
                            prevX = change.position.x
                            prevTime = now

                            tracker.addPosition(now, change.position)
                            glowCenter = Offset(change.position.x + with(density) { 4.dp.toPx() }, change.position.y + with(density) { 4.dp.toPx() })

                            if (!dragged && abs(change.position.x - startX) > touchSlop) {
                                dragged = true
                                lensJob.value?.cancel()
                            }
                            if (dragged) {
                                change.consume()
                                val rawPos = (change.position.x / slotPx) - 0.5f
                                val bandedPos = when {
                                    rawPos < 0f -> dockRubberBand(rawPos, 0.32f)
                                    rawPos > tabs.lastIndex -> tabs.lastIndex + dockRubberBand(rawPos - tabs.lastIndex, 0.32f)
                                    else -> rawPos
                                }
                                // Direct snap during drag for 1:1 zero-latency finger tracking
                                scope.launch { lensPos.snapTo(bandedPos) }

                                val speedSlotsPerSec = abs(dx / slotPx) / dtSec
                                animateJellyTo(
                                    target = 0.18f * dockSaturate(speedSlotsPerSec / 4.5f),
                                    damping = 0.50f,
                                    stiffness = 220f
                                )

                                val overshoot = change.position.x - change.position.x.coerceIn(0f, innerWidthPx)
                                stretchJob.value?.cancel()
                                stretchJob.value = scope.launch {
                                    stretchX.snapTo(dockRubberBand(overshoot, maxOverdragPx))
                                }

                                val nextIdx = rawPos.roundToInt().coerceIn(0, tabs.lastIndex)
                                if (nextIdx != activeIdx) {
                                    activeIdx = nextIdx
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                            }
                        }

                        var finalIdx = if (committed) activeIdx else currentTab
                        if (committed && dragged) {
                            val vx = tracker.calculateVelocity().x
                            finalIdx = (lensPos.value + (vx / slotPx) * 0.09f)
                                .roundToInt()
                                .coerceIn((activeIdx - 1).coerceAtLeast(0), (activeIdx + 1).coerceAtMost(tabs.lastIndex))
                        }

                        pointerActive = false
                        if (committed && finalIdx != currentTab) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            currentOnSelect(finalIdx)
                        }

                        // Parallel smooth settle: travel spring + crisp jelly bounce + quick non-sticky drop
                        lensJob.value?.cancel()
                        lensJob.value = scope.launch {
                            lensPos.animateTo(finalIdx.toFloat(), spring(dampingRatio = 0.76f, stiffness = 440f))
                        }
                        jellyJob.value?.cancel()
                        jellyJob.value = scope.launch {
                            jelly.animateTo(0f, spring(dampingRatio = 0.44f, stiffness = 200f))
                        }
                        liftJob.value?.cancel()
                        liftJob.value = scope.launch {
                            if (!dragged) delay(70L)
                            lift.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 420f))
                        }
                        swellJob.value?.cancel()
                        swellJob.value = scope.launch {
                            swell.animateTo(0f, spring(dampingRatio = 0.65f, stiffness = 340f))
                        }
                        stretchJob.value?.cancel()
                        stretchJob.value = scope.launch {
                            stretchX.animateTo(0f, spring(dampingRatio = 0.62f, stiffness = 340f))
                        }
                        glowJob.value?.cancel()
                        glowJob.value = scope.launch {
                            touchGlow.animateTo(0f, tween(340))
                        }
                    }
                }

                // Lens styling: soft elevated platter at rest -> translucent crystal droplet when lifted
                val clampedLift = lensLift.coerceIn(0f, 1f)
                val restLensColor = if (isDark) Color(0xFF2D3342) else Color(0xFFEAEEF6)
                val liftedLensColor = if (isDark) Color(0x47FFFFFF) else Color(0xCCFFFFFF)
                val lensFill = lerp(restLensColor, liftedLensColor, clampedLift * 0.68f)
                val lensBorderBrush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = lerp(if (isDark) 0.14f else 0.75f, 0.95f, clampedLift)),
                        Color.White.copy(alpha = lerp(0.03f, 0.28f, clampedLift)),
                        Color.Black.copy(alpha = lerp(if (isDark) 0.16f else 0.04f, 0.14f, clampedLift))
                    )
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(gestureModifier)
                ) {
                    // 1a. Dynamic Sliding Lens Background (unclipped so it swells past dock edges)
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val cr = lensRect.height * 0.5f
                        val corner = CornerRadius(cr, cr)
                        if (clampedLift > 0.04f) {
                            drawRoundRect(
                                color = Color.Black.copy(alpha = (if (isDark) 0.30f else 0.10f) * clampedLift),
                                topLeft = Offset(lensRect.left, lensRect.top + 5.dp.toPx() * clampedLift),
                                size = Size(lensRect.width, lensRect.height),
                                cornerRadius = corner
                            )
                        }
                        drawRoundRect(
                            color = lensFill,
                            topLeft = Offset(lensRect.left, lensRect.top),
                            size = Size(lensRect.width, lensRect.height),
                            cornerRadius = corner
                        )
                        drawRoundRect(
                            brush = lensBorderBrush,
                            topLeft = Offset(lensRect.left, lensRect.top),
                            size = Size(lensRect.width, lensRect.height),
                            cornerRadius = corner,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(
                                width = lerp(0.75.dp.toPx(), 1.25.dp.toPx(), clampedLift)
                            )
                        )
                    }

                    // 1b. Base muted layer with INVERSE clip (punches out lens area -> zero ghosting)
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawWithContent {
                                clipPath(lensPath, clipOp = ClipOp.Difference) {
                                    this@drawWithContent.drawContent()
                                }
                            }
                    ) {
                        tabs.forEachIndexed { idx, spec ->
                            val isSelected = idx == currentTab
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Tab
                                        selected = isSelected
                                        onClick {
                                            if (idx != currentTab) {
                                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                                currentOnSelect(idx)
                                            }
                                            true
                                        }
                                    },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = spec.selectedIcon,
                                    contentDescription = spec.label,
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(Modifier.height(1.dp))
                                Text(
                                    text = spec.label,
                                    fontSize = 10.5.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    // 1c. Magnified primary-tinted lens overlay (FORWARD clipped to lens capsule)
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .clearAndSetSemantics {}
                            .drawWithContent {
                                clipPath(lensPath, clipOp = ClipOp.Intersect) {
                                    this@drawWithContent.drawContent()
                                }
                            }
                    ) {
                        tabs.forEach { spec ->
                            val magScale = 1f + 0.13f * clampedLift
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .graphicsLayer {
                                        scaleX = magScale
                                        scaleY = magScale
                                    },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = spec.selectedIcon,
                                    contentDescription = null,
                                    tint = cs.primary,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(Modifier.height(1.dp))
                                Text(
                                    text = spec.label,
                                    fontSize = 10.5.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.primary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun InstallingOverlay(text: String) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.56f)),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.width(264.dp),
            shape = RoundedCornerShape(28.dp),
            color = cs.surfaceContainerHigh,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                ExpressiveLoadingIndicator(modifier = Modifier.size(40.dp), color = cs.primary)
                Spacer(Modifier.height(16.dp))
                Text("正在初始化内核", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                Spacer(Modifier.height(4.dp))
                Text(text, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
    }
}

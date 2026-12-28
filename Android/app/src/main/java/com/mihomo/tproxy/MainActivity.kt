package com.mihomo.tproxy

import android.Manifest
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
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
import com.mihomo.tproxy.ui.ConnectionsScreen
import com.mihomo.tproxy.ui.DiagnosticsScreen
import com.mihomo.tproxy.ui.DisclaimerScreen
import com.mihomo.tproxy.ui.ExpressiveLoadingIndicator
import com.mihomo.tproxy.ui.FlClashShadowStyle
import com.mihomo.tproxy.ui.HomeScreen
import com.mihomo.tproxy.ui.LocalFlClashColors
import com.mihomo.tproxy.ui.LogsScreen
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

    val topLevel = listOf(HOME, NODES, SUBS, SETTINGS)
}

class MainActivity : ComponentActivity() {
    private val pendingProfileUrl = mutableStateOf("")

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingProfileUrl.value = intent.getStringExtra(AutomationContract.EXTRA_PENDING_PROFILE_URL).orEmpty()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        val factory = AppViewModelFactory(appContainer)
        pendingProfileUrl.value = intent?.getStringExtra(AutomationContract.EXTRA_PENDING_PROFILE_URL).orEmpty()
        setContent {
            AppRoot(
                factory = factory,
                initialScreen = intent?.getStringExtra("screen") ?: "",
                pendingProfileUrl = pendingProfileUrl,
                onPendingProfileConsumed = { pendingProfileUrl.value = "" }
            )
        }
    }
}

@Composable
fun AppRoot(
    factory: AppViewModelFactory,
    initialScreen: String = "",
    pendingProfileUrl: androidx.compose.runtime.State<String> = mutableStateOf(""),
    onPendingProfileConsumed: () -> Unit = {}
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
    LaunchedEffect(pendingProfileUrl.value) {
        if (pendingProfileUrl.value.isNotBlank()) showAdd = true
    }
        var firstRunHandled by rememberSaveable { mutableStateOf(false) }
        var notifPrompted by rememberSaveable { mutableStateOf(false) }
        val snackbar = remember { SnackbarHostState() }

        val ctx = LocalContext.current
        val notifPermLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) HandoffNotifier.ensureChannel(ctx)
        }

        LaunchedEffect(coreState.ready, settings.notifyNetworkSwitch) {
            if (coreState.ready && settings.notifyNetworkSwitch && !notifPrompted &&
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

        LaunchedEffect(coreState.ready, profiles.size) {
            if (coreState.ready && coreState.rootOk && !firstRunHandled && profiles.isEmpty()) {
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
                                    onOpenApps = { navController.navigate(Routes.APPS) }
                                )
                            }
                            composable(Routes.NODES) {
                                NodesScreen(vm = nodesVm)
                            }
                            composable(Routes.SUBS) {
                                SubsScreen(vm = subsVm, onAddClick = { showAdd = true })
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
                        onDismiss = {
                            showAdd = false
                            onPendingProfileConsumed()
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
 * - Spring-driven lens capsule that lifts, magnifies, and wobbles like jelly when sliding
 * - Dual-layer clipped tinting (unselected muted labels below, primary tinted labels inside lens)
 * - Touch spotlight glow, whole-dock press swell, and horizontal rubber-band overdrag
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
    var isDragging by remember { mutableStateOf(false) }

    // Keep lens synced when selected tab changes externally
    LaunchedEffect(tab) {
        if (!isDragging && lensPos.targetValue != currentTab.toFloat()) {
            lensPos.animateTo(
                targetValue = currentTab.toFloat(),
                animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f)
            )
        }
    }

    // Drive jelly stretch/squash from lens velocity
    val lastPos = remember { mutableFloatStateOf(lensPos.value) }
    val lastVel = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(lensPos.value) {
        val v = lensPos.velocity
        val accel = (v - lastVel.floatValue) * 60f
        lastPos.floatValue = lensPos.value
        lastVel.floatValue = v
        val braking = (if (v >= 0f) -accel else accel).coerceAtLeast(0f)
        val target = (0.18f * dockSaturate(abs(v) / 3.2f) - 0.14f * dockSaturate(braking / 26f))
            .coerceIn(-0.16f, 0.22f)
        if (abs(target - jelly.targetValue) > 0.008f) {
            jelly.animateTo(
                targetValue = target,
                animationSpec = spring(dampingRatio = 0.42f, stiffness = 160f)
            )
        }
    }

    val dockBg = if (isDark) Color(0xE0222630) else Color(0xEBF7F8FA)
    val dockBorder = remember(isDark) {
        Brush.verticalGradient(
            if (isDark) {
                listOf(Color(0x47FFFFFF), Color(0x14FFFFFF), Color(0x33000000))
            } else {
                listOf(Color(0xCCFFFFFF), Color(0x33FFFFFF), Color(0x1F000000))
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
        val barScale = 1f + 0.032f * swell.value
        Box(
            modifier = Modifier
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .height(62.dp)
                .graphicsLayer {
                    scaleX = barScale * (1f + abs(stretchX.value) * 0.002f)
                    scaleY = barScale
                    translationX = stretchX.value
                }
                .flClashShadow(cornerRadius = 31.dp, style = FlClashShadowStyle.DOCK, isDark = isDark)
                .clip(CircleShape)
                .background(dockBg)
                .border(width = 1.dp, brush = dockBorder, shape = CircleShape)
        ) {
            // Subtle touch spotlight glow inside the glass bar
            val glowAlpha = (if (isDark) 0.12f else 0.10f) * touchGlow.value * touchGlow.value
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

                fun lensRectPx(): Rect {
                    val liftVal = lift.value.coerceIn(0f, 1.15f)
                    val j = jelly.value
                    val baseW = slotPx + with(density) { 10.dp.toPx() } * liftVal
                    val baseH = innerHeightPx + with(density) { 10.dp.toPx() } * liftVal
                    val w = (baseW * (1f + j)).coerceAtLeast(slotPx * 0.72f)
                    val h = (baseH * (1f - j * 1.15f)).coerceAtLeast(innerHeightPx * 0.72f)
                    val cx = (lensPos.value + 0.5f) * slotPx
                    val cy = innerHeightPx * 0.5f
                    return Rect(
                        left = cx - w * 0.5f,
                        top = cy - h * 0.5f,
                        right = cx + w * 0.5f,
                        bottom = cy + h * 0.5f
                    )
                }

                val gestureModifier = Modifier.pointerInput(tabs.size, slotPx, innerWidthPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startX = down.position.x
                        var dragged = false
                        var activeIdx = (startX / slotPx).toInt().coerceIn(0, tabs.lastIndex)
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        glowCenter = down.position
                        isDragging = false

                        scope.launch {
                            swell.animateTo(1f, spring(dampingRatio = 0.59f, stiffness = 311f))
                        }
                        scope.launch {
                            lift.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 480f))
                        }
                        scope.launch {
                            touchGlow.animateTo(1f, spring(dampingRatio = 1f, stiffness = 900f))
                        }
                        scope.launch {
                            lensPos.animateTo(activeIdx.toFloat(), spring(dampingRatio = 0.78f, stiffness = 460f))
                        }

                        var lastUpTime = down.uptimeMillis
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                lastUpTime = change.uptimeMillis
                                change.consume()
                                break
                            }
                            tracker.addPosition(change.uptimeMillis, change.position)
                            glowCenter = change.position
                            if (!dragged && abs(change.position.x - startX) > touchSlop) {
                                dragged = true
                                isDragging = true
                            }
                            if (dragged) {
                                change.consume()
                                val rawPos = (change.position.x / slotPx) - 0.5f
                                val bandedPos = when {
                                    rawPos < 0f -> dockRubberBand(rawPos, 0.35f)
                                    rawPos > tabs.lastIndex -> tabs.lastIndex + dockRubberBand(rawPos - tabs.lastIndex, 0.35f)
                                    else -> rawPos
                                }
                                val overshoot = change.position.x - change.position.x.coerceIn(0f, innerWidthPx)
                                scope.launch {
                                    stretchX.animateTo(
                                        dockRubberBand(overshoot, maxOverdragPx),
                                        spring(dampingRatio = 0.92f, stiffness = 1200f)
                                    )
                                }
                                scope.launch {
                                    lensPos.animateTo(
                                        bandedPos,
                                        spring(dampingRatio = 0.90f, stiffness = 1024f)
                                    )
                                }
                                val nextIdx = rawPos.roundToInt().coerceIn(0, tabs.lastIndex)
                                if (nextIdx != activeIdx) {
                                    activeIdx = nextIdx
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                            }
                        }

                        var finalIdx = activeIdx
                        if (dragged) {
                            val vx = tracker.calculateVelocity().x
                            val projected = (lensPos.targetValue + (vx / slotPx) * 0.1f)
                                .roundToInt()
                                .coerceIn((activeIdx - 1).coerceAtLeast(0), (activeIdx + 1).coerceAtMost(tabs.lastIndex))
                            finalIdx = projected
                        }

                        isDragging = false
                        if (finalIdx != currentTab) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            currentOnSelect(finalIdx)
                        }

                        scope.launch {
                            lensPos.animateTo(finalIdx.toFloat(), spring(dampingRatio = 0.78f, stiffness = 420f))
                            lift.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 380f))
                        }
                        scope.launch {
                            swell.animateTo(0f, spring(dampingRatio = 0.6f, stiffness = 311f))
                        }
                        scope.launch {
                            stretchX.animateTo(0f, spring(dampingRatio = 0.6f, stiffness = 311f))
                        }
                        scope.launch {
                            touchGlow.animateTo(0f, tween(380))
                        }
                    }
                }

                // Dynamic Lens Capsule (resting soft pill -> lifted crystal glass droplet)
                val rect = lensRectPx()
                val lensLift = lift.value.coerceIn(0f, 1f)
                val restLensColor = if (isDark) Color(0xCC0D1016) else Color(0xFFE4E7EE)
                val liftedLensColor = if (isDark) Color(0x66FFFFFF) else Color(0xD8FFFFFF)
                val lensFill = lerp(restLensColor, liftedLensColor, lensLift * 0.42f)
                val lensBorderBrush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = lerp(if (isDark) 0.08f else 0.55f, 0.90f, lensLift)),
                        Color.White.copy(alpha = lerp(0.02f, 0.25f, lensLift)),
                        Color.Black.copy(alpha = lerp(0.02f, 0.14f, lensLift))
                    )
                )

                val lensClipShape = remember(rect.left, rect.top, rect.right, rect.bottom) {
                    GenericShape { _, _ ->
                        val cr = rect.height * 0.5f
                        addRoundRect(RoundRect(rect, CornerRadius(cr, cr)))
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(gestureModifier)
                ) {
                    // 1. Sliding Lens Background
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val cr = rect.height * 0.5f
                        val corner = CornerRadius(cr, cr)
                        if (lensLift > 0.05f) {
                            drawRoundRect(
                                color = Color.Black.copy(alpha = (if (isDark) 0.28f else 0.08f) * lensLift),
                                topLeft = Offset(rect.left, rect.top + 4.dp.toPx() * lensLift),
                                size = Size(rect.width, rect.height),
                                cornerRadius = corner
                            )
                        }
                        drawRoundRect(
                            color = lensFill,
                            topLeft = Offset(rect.left, rect.top),
                            size = Size(rect.width, rect.height),
                            cornerRadius = corner
                        )
                        drawRoundRect(
                            brush = lensBorderBrush,
                            topLeft = Offset(rect.left, rect.top),
                            size = Size(rect.width, rect.height),
                            cornerRadius = corner,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(
                                width = lerp(0.6.dp.toPx(), 1.2.dp.toPx(), lensLift)
                            )
                        )
                    }

                    // 2. Base layer: muted icons + labels with semantic click targets (for TalkBack & tests)
                    Row(modifier = Modifier.fillMaxSize()) {
                        tabs.forEachIndexed { idx, spec ->
                            val selected = idx == currentTab
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Tab
                                        this.selected = selected
                                    }
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = {
                                            if (idx != currentTab) {
                                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                                currentOnSelect(idx)
                                            }
                                        }
                                    ),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = if (selected) spec.selectedIcon else spec.unselectedIcon,
                                    contentDescription = spec.label,
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp)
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

                    // 3. Clipped magnified primary-tinted lens overlay (no duplicate semantics)
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(lensClipShape)
                            .clearAndSetSemantics {}
                    ) {
                        tabs.forEach { spec ->
                            val magScale = 1f + 0.12f * lensLift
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
                                    modifier = Modifier.size(22.dp)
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

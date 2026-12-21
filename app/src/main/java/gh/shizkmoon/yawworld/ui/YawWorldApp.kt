package gh.shizkmoon.yawworld.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import gh.shizkmoon.yawworld.data.AppContainer
import gh.shizkmoon.yawworld.data.model.AuthState
import gh.shizkmoon.yawworld.data.model.CampusUser
import gh.shizkmoon.yawworld.data.model.RunStatus
import gh.shizkmoon.yawworld.ui.profile.ProfileViewModel
import gh.shizkmoon.yawworld.ui.auth.AuthViewModel
import gh.shizkmoon.yawworld.ui.auth.LoginScreen
import gh.shizkmoon.yawworld.ui.auth.rememberGeeTestSolver
import gh.shizkmoon.yawworld.ui.profile.ProfileScreen
import gh.shizkmoon.yawworld.ui.progress.ProgressScreen
import gh.shizkmoon.yawworld.ui.progress.ProgressViewModel
import gh.shizkmoon.yawworld.ui.simulator.SimulatorScreen
import gh.shizkmoon.yawworld.ui.simulator.SimulatorViewModel
import gh.shizkmoon.yawworld.ui.run.RunScreen
import gh.shizkmoon.yawworld.ui.history.HistoryDetailScreen
import gh.shizkmoon.yawworld.ui.history.HistoryScreen
import gh.shizkmoon.yawworld.ui.history.RunHistoryViewModel
import gh.shizkmoon.yawworld.ui.run.RunViewModel
import gh.shizkmoon.yawworld.ui.teacher.TeacherScreen
import gh.shizkmoon.yawworld.ui.teacher.TeacherViewModel
import gh.shizkmoon.yawworld.ui.theme.YawMotion
import kotlinx.coroutines.launch

@Composable
fun YawWorldApp(
    container: AppContainer,
    authViewModel: AuthViewModel,
) {
    val authState by authViewModel.authState.collectAsStateWithLifecycle()
    val authError by authViewModel.error.collectAsStateWithLifecycle()
    val geeTestSolver = rememberGeeTestSolver()

    when (val state = authState) {
        is AuthState.SignedIn -> SignedInApp(
            container = container,
            user = state.user,
            onSignOut = authViewModel::signOut,
        )

        AuthState.SignedOut,
        AuthState.GeeTestRequired,
        AuthState.VerifyingCaptcha,
        AuthState.SigningIn,
        -> {
            // 记住密码: the checkbox owns the storage directly — checking stores the fields as
            // they stand, unchecking wipes the pair. The sign-in outcome defers to the same
            // checkbox via the boolean on onLiveSignIn (AuthViewModel). remembered only seeds
            // the first composition's prefill.
            val remembered = remember { container.rememberedCredentials.read() }
            LoginScreen(
                authState = authState,
                errorMessage = authError,
                remembered = remembered,
                onToggleRememberPassword = { checked, account, password ->
                    if (checked) {
                        container.rememberedCredentials.write(
                            gh.shizkmoon.yawworld.data.auth.RememberedCredentials(account.trim(), password),
                        )
                    } else {
                        container.rememberedCredentials.clear()
                    }
                },
                onLiveSignIn = { account, password, rememberPassword ->
                    authViewModel.signIn(account, password, geeTestSolver, rememberPassword)
                },
            )
        }
    }
}


@Composable
private fun SignedInApp(
    container: AppContainer,
    user: CampusUser,
    onSignOut: () -> Unit,
) {
    val runViewModel: RunViewModel = viewModel(factory = RunViewModel.factory(container))
    val teacherViewModel: TeacherViewModel = viewModel(factory = TeacherViewModel.factory(container))
    val historyViewModel: RunHistoryViewModel = viewModel(
        factory = RunHistoryViewModel.factory(
            repository = container.runHistoryRepository,
            schoolRoadsRepository = container.schoolRoadsRepository,
            schoolName = { container.sessionStore.session.value?.school },
            campusRepository = container.campusRepository,
            locationAnchor = { container.locationProvider.currentFix()?.gcj02 },
            semesterSpans = container.semesterSpans,
            modState = container.schoolModState,
        ),
    )
    val profileViewModel: ProfileViewModel = viewModel(
        factory = ProfileViewModel.factory(
            container = container,
            displayName = user.displayName,
            school = user.school,
            studentNo = user.studentNo,
        ),
    )
    // Held by the shell rather than by the destination: the 模拟 page's start point and
    // parameters are a plan the runner is still editing, and it must survive a look at 跑步.
    val simulatorViewModel: SimulatorViewModel = viewModel(
        factory = SimulatorViewModel.factory(container),
    )
    val selectedTeacher by container.accountDomain.selectedTeacher.collectAsStateWithLifecycle()
    // The shell reads the run status for one reason: a live run owns the whole screen. While
    // RUNNING or PAUSED the bottom navigation is hidden, which hands the map the bar's 80 dp and,
    // more importantly, removes the two taps that could leave the console mid-run.
    val runStatus by runViewModel.uiState.collectAsStateWithLifecycle()
    val running = runStatus.status == RunStatus.RUNNING || runStatus.status == RunStatus.PAUSED
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val selectedTab = when {
        currentRoute?.startsWith(Routes.PROGRESS) == true -> MainTab.PROGRESS
        currentRoute?.startsWith(Routes.PROFILE) == true -> MainTab.PROFILE
        currentRoute?.startsWith(Routes.SIMULATOR) == true -> MainTab.SIMULATOR
        else -> MainTab.RUN
    }
    val haptics = LocalHapticFeedback.current

    val notify: (String) -> Unit = { message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    // There is no shell-level app bar. Each root page carries its own TopAppBar, so the campus name
    // sits on 跑步 and 我的 keeps its page title.
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (running) {
                // The bar is the shell's only claim on the gesture inset, so hiding it while a run
                // is live has to leave the strip reserved: the console's panel would otherwise
                // land under the system pill.
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsBottomHeight(WindowInsets.navigationBars),
                )
            } else {
                // Stock M3 navigation: a docked `NavigationBar` with M3's own indicator, ripple,
                // selected colours and 80 dp height. The pages end above it, because Scaffold
                // hands its height down as content padding.
                NavigationBar {
                    MainTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = selectedTab == tab,
                            onClick = {
                                navigateToTab(navController, tab, selectedTab, haptics)
                            },
                            icon = { Icon(imageVector = tab.icon, contentDescription = null) },
                            label = { Text(tab.label) },
                            modifier = Modifier.testTag(tab.testTag),
                        )
                    }
                }
            }
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    // While the bar is up Scaffold puts the snackbar above it. While a run is live
                    // there is no bar and the console's panel owns the bottom of the screen, so
                    // the lift is the shell's, and only in that state.
                    .padding(bottom = if (running) RUN_SNACKBAR_LIFT else 0.dp)
                    .testTag("snackbar_host"),
            )
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            // Back to the live run console (2026-12-06 用户口径：启动页改回实跑页). The 实跑 page
            // fetches the checkpoint points the 模拟 page then inherits off the shared board, so
            // the app's first page is the one that talks to the server.
            startDestination = Routes.RUN,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            enterTransition = { pageEnter() },
            exitTransition = { pageExit() },
            popEnterTransition = { pagePopEnter() },
            popExitTransition = { pagePopExit() },
        ) {
            composable(Routes.RUN) {
                OpaquePage {
                    RunScreen(
                        viewModel = runViewModel,
                        displayName = user.displayName,
                        // Routed through profile on purpose: 老师绑定 lives under 我的, so a runner
                        // who taps 去绑定 from the console and then presses system back lands on
                        // 我的 rather than back on the console with nothing gained.
                        onBindTeacher = {
                            navController.navigate(Routes.PROFILE) {
                                launchSingleTop = true
                            }
                            navController.navigate(Routes.TEACHER) {
                                launchSingleTop = true
                            }
                        },
                        onMessage = notify,
                    )
                }
            }

            composable(Routes.SIMULATOR) {
                OpaquePage {
                    SimulatorScreen(viewModel = simulatorViewModel)
                }
            }

            composable(Routes.PROGRESS) {
                OpaquePage {
                    val progressViewModel: ProgressViewModel = viewModel(
                        factory = ProgressViewModel.factory(container),
                    )
                    ProgressScreen(
                        profileViewModel = profileViewModel,
                        progressViewModel = progressViewModel,
                        selectedTeacher = selectedTeacher,
                        onOpenHistory = {
                            navController.navigate(Routes.HISTORY) {
                                launchSingleTop = true
                            }
                        },
                    )
                }
            }

            composable(Routes.PROFILE) {
                OpaquePage {
                    ProfileScreen(
                        user = user,
                        profileViewModel = profileViewModel,
                        modState = container.schoolModState,
                        onSignOut = onSignOut,
                    )
                }
            }

            composable(Routes.TEACHER) {
                OpaquePage {
                    TeacherScreen(
                        viewModel = teacherViewModel,
                        onMessage = notify,
                        onBack = { navController.popBackStack() },
                    )
                }
            }

            composable(Routes.HISTORY) {
                OpaquePage {
                    HistoryScreen(
                        viewModel = historyViewModel,
                        onBack = { navController.popBackStack() },
                        onOpenRecord = { uuid, rrid ->
                            historyViewModel.open(uuid, rrid)
                            navController.navigate(Routes.HISTORY_DETAIL) {
                                launchSingleTop = true
                            }
                        },
                        // 成绩归属的改绑入口：从记录页进老师页，返回落在记录页。
                        onBindTeacher = {
                            navController.navigate(Routes.TEACHER) {
                                launchSingleTop = true
                            }
                        },
                    )
                }
            }

            composable(Routes.HISTORY_DETAIL) {
                OpaquePage {
                    HistoryDetailScreen(
                        viewModel = historyViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
            }
        }
    }
}

/**
 * One tab tap, one navigation.
 *
 * On a second-level page the tap means "go back to this tab's root"; since the tab root is
 * already the first entry under the child page, that is exactly one `popBackStack`. Navigating
 * first and then popping queues two graph operations and the viewer sees the push transition run
 * and then immediately reverse.
 */
private fun navigateToTab(
    navController: NavHostController,
    tab: MainTab,
    selectedTab: MainTab,
    haptics: HapticFeedback,
) {
    val route = navController.currentDestination?.route
    if (route == tab.route && selectedTab == tab) return

    // Only a real selection change gets the tick; re-tapping the tab you are on is a no-op.
    if (selectedTab != tab) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    val atTabRoot = route == tab.route
    val childOfTab = route != null && !isRootTab(route) && route.startsWith(tab.route)

    if (atTabRoot) {
        // Already standing on the root: collapsing a restored child is all there is to do.
        navController.popBackStack(tab.route, inclusive = false)
        return
    }
    if (childOfTab) {
        navController.popBackStack(tab.route, inclusive = false)
        return
    }

    navController.navigate(tab.route) {
        popUpTo(navController.graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * Enter, by direction.
 *
 * A **root-tab change** is a fade-through: the outgoing page fades on `fastEffects` (3800) while the
 * incoming one fades in on `effects` (1600) from `scaleIn(0.92)` to 1.0. The two springs' time
 * constants are what stagger them — the old page is at zero alpha inside ~40 ms while the new one
 * is still rising — so there is no hand-tuned delay to keep in sync with a duration.
 *
 * A **push** is M3 shared-axis X, not a full-page slide: the new page travels in from the trailing
 * edge by 1/10 of the width (~36 dp on a 360 dp phone) and does not scale; the page it covers slides
 * 1/24 towards the leading edge and shrinks to 0.92 anchored on its leading edge, i.e. away from
 * where the new page arrives. Thirty dp of displacement plus a scale is enough to read as "forward";
 * a whole-screen slide reads as a carousel.
 */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.pageEnter(): EnterTransition {
    val from = initialState.destination.route
    val to = targetState.destination.route
    return if (isRootTab(from) && isRootTab(to)) {
        fadeIn(animationSpec = YawMotion.effects()) +
            scaleIn(animationSpec = YawMotion.spatial(), initialScale = 0.92f)
    } else {
        fadeIn(animationSpec = YawMotion.effects()) +
            slideInHorizontally(animationSpec = YawMotion.spatial()) { it / SHARED_AXIS_ENTER }
    }
}

/**
 * Exit, by direction.
 *
 * Root tab: fade only, and fast (see [pageEnter]). Push: the old page recedes left by 1/24 and
 * scales to 0.92 about its leading edge, fading out on `fastEffects` so it is gone before the new
 * page's content arrives.
 */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.pageExit(): ExitTransition {
    val from = initialState.destination.route
    val to = targetState.destination.route
    return if (isRootTab(from) && isRootTab(to)) {
        fadeOut(animationSpec = YawMotion.fastEffects()) +
            scaleOut(animationSpec = YawMotion.spatial(), targetScale = 0.92f)
    } else {
        fadeOut(animationSpec = YawMotion.fastEffects()) +
            slideOutHorizontally(animationSpec = YawMotion.spatial()) { -it / SHARED_AXIS_RECEDE } +
            scaleOut(
                animationSpec = YawMotion.spatial(),
                targetScale = 0.92f,
                transformOrigin = TransformOrigin(0f, 0.5f),
            )
    }
}

/**
 * Pop-in: the mirror of [pageEnter]. The parent is the page *underneath*, so it grows from 0.92
 * back to 1.0 anchored on the trailing edge (the side the child is leaving towards) and slides back
 * the 1/24 the push moved it. It never travels in from the far edge — that read as a second push.
 */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.pagePopEnter(): EnterTransition =
    fadeIn(animationSpec = YawMotion.effects()) +
        slideInHorizontally(animationSpec = YawMotion.spatial()) { -it / SHARED_AXIS_RECEDE } +
        scaleIn(
            animationSpec = YawMotion.spatial(),
            initialScale = 0.92f,
            transformOrigin = TransformOrigin(1f, 0.5f),
        )

/** Pop-out: the child leaves to the trailing edge, shrinking away from the parent it reveals. */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.pagePopExit(): ExitTransition =
    fadeOut(animationSpec = YawMotion.fastEffects()) +
        slideOutHorizontally(animationSpec = YawMotion.spatial()) { it / SHARED_AXIS_ENTER } +
        scaleOut(
            animationSpec = YawMotion.spatial(),
            targetScale = 0.92f,
            transformOrigin = TransformOrigin(0f, 0.5f),
        )

/**
 * Shared-axis displacement as a fraction of the page width: 1/10 ≈ 36 dp in, 1/24 ≈ 15 dp for the
 * page being covered. Both are M3-scale offsets (∼30 dp), not screen-proportional slides.
 */
private const val SHARED_AXIS_ENTER = 10
private const val SHARED_AXIS_RECEDE = 24

/** The three destinations that own the shell's bottom bar; every other route is a child page. */
private fun isRootTab(route: String?): Boolean =
    route == Routes.PROGRESS || route == Routes.RUN || route == Routes.SIMULATOR || route == Routes.PROFILE

/**
 * An opaque backing for one navigation destination.
 *
 * During a transition both destinations are composed. Each gets its own `background` in the theme's
 * page colour: without it the two page contents are literally visible at once through each other
 * (task 13's first finding). A fade that multiplies the whole page's alpha still shows only the top
 * layer because this backing fades with it — but a page with no backing of its own would let the
 * layer beneath through before either fades.
 */
@Composable
private fun OpaquePage(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface,
        content = content,
    )
}

private object Routes {
    const val PROGRESS = "progress"
    const val RUN = "run"
    const val SIMULATOR = "simulator"
    const val PROFILE = "profile"
    const val TEACHER = "profile/teacher"
    const val HISTORY = "profile/history"
    const val HISTORY_DETAIL = "profile/history/detail"
}

/**
 * How far the snackbar is lifted while a run is live.
 *
 * With the navigation bar showing, Scaffold places the snackbar above it and the shell adds
 * nothing. With the bar hidden the console's panel sits at the bottom of the page instead, so the
 * host is lifted by this much to land above the panel rather than on the 完成 button.
 */
internal val RUN_SNACKBAR_LIFT = 96.dp

private enum class MainTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val testTag: String,
) {
    PROGRESS(Routes.PROGRESS, "进展", Icons.Rounded.Insights, "tab_progress"),
    RUN(Routes.RUN, "跑步", Icons.Rounded.DirectionsRun, "tab_run"),
    SIMULATOR(Routes.SIMULATOR, "模拟", Icons.Rounded.Timeline, "tab_simulator"),
    PROFILE(Routes.PROFILE, "我的", Icons.Rounded.Person, "tab_profile"),
}

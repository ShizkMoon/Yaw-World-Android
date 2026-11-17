package com.campusrun.client.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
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
import com.campusrun.client.data.AppContainer
import com.campusrun.client.data.model.AuthState
import com.campusrun.client.data.model.CampusUser
import com.campusrun.client.data.model.RunStatus
import com.campusrun.client.data.profile.ProfileViewModel
import com.campusrun.client.ui.auth.AuthViewModel
import com.campusrun.client.ui.auth.LoginScreen
import com.campusrun.client.ui.auth.rememberGeeTestSolver
import com.campusrun.client.ui.profile.ProfileScreen
import com.campusrun.client.ui.run.RunScreen
import com.campusrun.client.ui.run.RunViewModel
import com.campusrun.client.ui.teacher.TeacherScreen
import com.campusrun.client.ui.teacher.TeacherViewModel
import com.campusrun.client.ui.theme.CampusMotion
import com.campusrun.client.ui.theme.LocalCampusStyle
import com.campusrun.client.ui.theme.floatingSurface
import kotlinx.coroutines.launch

@Composable
fun CampusRunApp(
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
            isLive = container.isLive,
            onSignOut = authViewModel::signOut,
        )

        AuthState.SignedOut,
        AuthState.GeeTestRequired,
        AuthState.VerifyingCaptcha,
        AuthState.SigningIn,
        -> LoginScreen(
            authState = authState,
            errorMessage = authError,
            isLive = container.isLive,
            onDemoLogin = authViewModel::enterDemo,
            onLiveSignIn = { account, password ->
                authViewModel.signIn(account, password, geeTestSolver)
            },
        )
    }
}

@Composable
private fun SignedInApp(
    container: AppContainer,
    user: CampusUser,
    isLive: Boolean,
    onSignOut: () -> Unit,
) {
    val runViewModel: RunViewModel = viewModel(factory = RunViewModel.factory(container))
    val teacherViewModel: TeacherViewModel = viewModel(factory = TeacherViewModel.factory(container))
    val profileViewModel: ProfileViewModel = viewModel(
        factory = ProfileViewModel.factory(
            container = container,
            displayName = user.displayName,
            school = user.school,
            studentNo = user.studentNo,
        ),
    )
    val selectedTeacher by container.selectedTeacherStore.selected.collectAsStateWithLifecycle()
    // The shell reads the run status for one reason: a live run owns the whole screen. While
    // RUNNING or PAUSED the bottom navigation is hidden, which hands the map ~80 dp and, more
    // importantly, removes the two taps that could leave the console mid-run.
    val runStatus by runViewModel.uiState.collectAsStateWithLifecycle()
    val running = runStatus.status == RunStatus.RUNNING || runStatus.status == RunStatus.PAUSED
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val selectedTab = if (currentRoute?.startsWith(Routes.PROFILE) == true) {
        MainTab.PROFILE
    } else {
        MainTab.RUN
    }
    val haptics = LocalHapticFeedback.current

    val notify: (String) -> Unit = { message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    // There is no shell-level app bar any more. Each root page carries its own TopAppBar, so the
    // campus name sits on 跑步 and 我的 keeps its page title — the product name and "第三方客户端"
    // no longer take 64 dp off the top of a screen whose subject is the map.
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            Column {
            // A run in progress or paused has nowhere else to be: the bar slides away on the
            // slow spatial spring, the map takes the freed height, and 结束 lives on the button
            // instead of on a tab.
            AnimatedVisibility(
                visible = !running,
                enter = expandVertically(CampusMotion.slowSpatial()) +
                    fadeIn(CampusMotion.slowEffects()),
                exit = shrinkVertically(CampusMotion.slowSpatial()) +
                    fadeOut(CampusMotion.fastEffects()),
            ) {
                FloatingNavBar(
                    selectedTab = selectedTab,
                    onSelect = { tab -> navigateToTab(navController, tab, selectedTab, haptics) },
                )
            }
            // The gesture inset used to be claimed by the runner's own panel only, and the panel
            // is *inside* `Scaffold`'s content: the shell's `innerPadding.bottom` collapsed to 0
            // with the bar hidden, so the panel's 12 dp `navigationBarsPadding` had nothing to pad
            // against and the whole console sat one gesture-bar-height too low, with its button
            // under the system pill. Reserve the inset here, where the bar used to reserve it, and
            // only while the bar is gone — `FloatingNavBar` applies `navigationBarsPadding` itself,
            // so reserving in both states would paint a second empty strip below the capsule.
            if (running) {
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsBottomHeight(WindowInsets.navigationBars),
                )
            }
            }
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .padding(bottom = SNACKBAR_BOTTOM_INSET)
                    .testTag("snackbar_host"),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                // The console panel pads itself by the gesture inset so its shadow reaches the
                // screen edge. Without consuming the inset here that padding would be applied a
                // second time, on top of the bar's reserved height, leaving a dead strip.
        ) {
            NavHost(
                navController = navController,
                startDestination = Routes.RUN,
                modifier = Modifier.fillMaxSize(),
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
                            // Routed through profile on purpose: 老师绑定 lives under 我的, so a
                            // runner who taps 去绑定 from the console and then presses system back
                            // lands on 我的 rather than back on the console with nothing gained.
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

                composable(Routes.PROFILE) {
                    OpaquePage {
                        ProfileScreen(
                            user = user,
                            isLive = isLive,
                            profileViewModel = profileViewModel,
                            selectedTeacher = selectedTeacher,
                            onChooseTeacher = {
                                navController.navigate(Routes.TEACHER) {
                                    launchSingleTop = true
                                }
                            },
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
        fadeIn(animationSpec = CampusMotion.effects()) +
            scaleIn(animationSpec = CampusMotion.spatial(), initialScale = 0.92f)
    } else {
        fadeIn(animationSpec = CampusMotion.effects()) +
            slideInHorizontally(animationSpec = CampusMotion.spatial()) { it / SHARED_AXIS_ENTER }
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
        fadeOut(animationSpec = CampusMotion.fastEffects()) +
            scaleOut(animationSpec = CampusMotion.spatial(), targetScale = 0.92f)
    } else {
        fadeOut(animationSpec = CampusMotion.fastEffects()) +
            slideOutHorizontally(animationSpec = CampusMotion.spatial()) { -it / SHARED_AXIS_RECEDE } +
            scaleOut(
                animationSpec = CampusMotion.spatial(),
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
    fadeIn(animationSpec = CampusMotion.effects()) +
        slideInHorizontally(animationSpec = CampusMotion.spatial()) { -it / SHARED_AXIS_RECEDE } +
        scaleIn(
            animationSpec = CampusMotion.spatial(),
            initialScale = 0.92f,
            transformOrigin = TransformOrigin(1f, 0.5f),
        )

/** Pop-out: the child leaves to the trailing edge, shrinking away from the parent it reveals. */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.pagePopExit(): ExitTransition =
    fadeOut(animationSpec = CampusMotion.fastEffects()) +
        slideOutHorizontally(animationSpec = CampusMotion.spatial()) { it / SHARED_AXIS_ENTER } +
        scaleOut(
            animationSpec = CampusMotion.spatial(),
            targetScale = 0.92f,
            transformOrigin = TransformOrigin(0f, 0.5f),
        )

/**
 * Shared-axis displacement as a fraction of the page width: 1/10 ≈ 36 dp in, 1/24 ≈ 15 dp for the
 * page being covered. Both are M3-scale offsets (∼30 dp), not screen-proportional slides.
 */
private const val SHARED_AXIS_ENTER = 10
private const val SHARED_AXIS_RECEDE = 24

/** The two destinations that own the shell's bottom bar; every other route is a child page. */
private fun isRootTab(route: String?): Boolean =
    route == Routes.RUN || route == Routes.PROFILE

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
        color = MaterialTheme.colorScheme.background,
        content = content,
    )
}

private object Routes {
    const val RUN = "run"
    const val PROFILE = "profile"
    const val TEACHER = "profile/teacher"
}

/**
 * N2 (smoke round 2): the snackbar was drawn at y≈1960–2130 over `run_panel`, hiding "开始定点跑" /
 * "完成" for the ~4 s it is visible. The host is lifted above the bottom bar plus a gap, so it
 * lands above the action panel instead of on it.
 */
internal val SNACKBAR_BOTTOM_INSET = 96.dp

private enum class MainTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val testTag: String,
) {
    RUN(Routes.RUN, "跑步", Icons.Rounded.DirectionsRun, "tab_run"),
    PROFILE(Routes.PROFILE, "我的", Icons.Rounded.Person, "tab_profile"),
}

/**
 * The shell's bottom navigation as a capsule that floats 24 dp off each side and 12 dp off the
 * bottom.
 *
 * M3's `NavigationBar` is a full-width slab welded to the bottom edge. The capsule keeps the same
 * slot and the same reserved height, but its rounded ends and the gap around it let the page read
 * as continuous underneath, which is the silhouette the console's map card (20–28 dp) already
 * speaks. Elevation comes from the skin ([LocalCampusStyle]'s `panelElevation`) instead of a
 * literal, so One UI keeps its 4 dp and HyperOS its 1 dp. The capsule shape itself is not a skin
 * token: it is the bar's design language on all five.
 */
@Composable
private fun FloatingNavBar(
    selectedTab: MainTab,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            // `NavigationBar` claimed the gesture inset internally; the capsule has to claim it
            // itself or the system pill sits on top of the lower edge.
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp),
        shape = RoundedCornerShape(50),
        // floatingSurface, not surfaceContainer: the capsule is a raised layer over the page, so the
        // selected item's primaryContainer needs a step between it and the bar to read. It is the
        // token every floating layer shares, which is why the map card and the panel match it.
        color = MaterialTheme.colorScheme.floatingSurface,
        shadowElevation = LocalCampusStyle.current.panelElevation,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MainTab.entries.forEach { tab ->
                FloatingNavItem(
                    tab = tab,
                    selected = selectedTab == tab,
                    onClick = { onSelect(tab) },
                )
            }
        }
    }
}

/**
 * One tab inside the capsule: icon over label, on a `primaryContainer` pill while selected.
 *
 * The whole item is the tap target and the pill, not just the icon: `selectable` clips its ripple
 * to the capsule and publishes `Selected` plus `Role.Tab`, which is what `assertIsSelected()` and
 * TalkBack read. The label is the item's description, so the icon carries none and TalkBack does
 * not say "跑步, 跑步". Colours move on the effects spring, the critically damped family, so a tab
 * change cannot flash through a hue on its way to the target.
 *
 * The selected pair is onPrimaryContainer on primaryContainer (light #002018 on #B9F0D9 ≈ 12:1;
 * dark #A0F3D3 on #00513F ≈ 7:1), the contrast the M3 bar had.
 */
@Composable
private fun FloatingNavItem(
    tab: MainTab,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(
        targetValue = if (selected) colors.primaryContainer else Color.Transparent,
        animationSpec = CampusMotion.effects(),
        label = "nav_item_container",
    )
    val content by animateColorAsState(
        targetValue = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
        animationSpec = CampusMotion.effects(),
        label = "nav_item_content",
    )
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(container)
            .selectable(
                selected = selected,
                role = Role.Tab,
                onClick = onClick,
            )
            .testTag(tab.testTag)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = tab.icon,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(23.dp),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = tab.label,
            color = content,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
        )
    }
}

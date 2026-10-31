package com.campusrun.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.campusrun.client.BuildConfig
import com.campusrun.client.data.AppContainer
import com.campusrun.client.data.model.AuthState
import com.campusrun.client.data.model.CampusUser
import com.campusrun.client.data.profile.ProfileViewModel
import com.campusrun.client.ui.auth.AuthViewModel
import com.campusrun.client.ui.auth.LoginScreen
import com.campusrun.client.ui.auth.rememberGeeTestSolver
import com.campusrun.client.ui.components.Hairline
import com.campusrun.client.ui.components.StatusPill
import com.campusrun.client.ui.profile.HistoryScreen
import com.campusrun.client.ui.profile.ProfileScreen
import com.campusrun.client.ui.run.RunScreen
import com.campusrun.client.ui.run.RunViewModel
import com.campusrun.client.ui.teacher.TeacherScreen
import com.campusrun.client.ui.teacher.TeacherViewModel
import com.campusrun.client.util.BuildLabels
import com.google.gson.JsonParser
import java.io.File
import kotlinx.coroutines.launch

@Composable
fun CampusRunApp(
    container: AppContainer,
    authViewModel: AuthViewModel,
) {
    val authState by authViewModel.authState.collectAsStateWithLifecycle()
    val authError by authViewModel.error.collectAsStateWithLifecycle()
    val geeTestSolver = rememberGeeTestSolver()

    // Debug-only: `files/autologin.json` = {"account":"...","password":"..."} logs in on launch
    // so field-by-field request experiments do not depend on UI automation.
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        if (!BuildConfig.DEBUG) return@LaunchedEffect
        runCatching {
            val file = File(context.getExternalFilesDir(null), "autologin.json")
            if (file.exists()) {
                val json = JsonParser.parseString(file.readText()).asJsonObject
                authViewModel.signIn(
                    json["account"].asString,
                    json["password"].asString,
                    geeTestSolver,
                )
            }
        }
    }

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
    val showTopBar = currentRoute == null ||
        currentRoute == Routes.RUN ||
        currentRoute == Routes.PROFILE

    val notify: (String) -> Unit = { message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    fun navigateToTab(tab: MainTab) {
        navController.navigate(tab.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
        // Restoring a tab can also restore the second-level page it was left on. A bottom-bar tap
        // is an explicit request for the tab root, so collapse any restored child page.
        navController.popBackStack(tab.route, inclusive = false)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            if (showTopBar) {
                CampusTopBar(isLive = isLive)
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 2.dp,
            ) {
                MainTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { navigateToTab(tab) },
                        icon = {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                modifier = Modifier.size(23.dp),
                            )
                        },
                        label = { Text(tab.label) },
                        modifier = Modifier.testTag(tab.testTag),
                        // P2-3: the selected pair is onPrimaryContainer on primaryContainer
                        // (light #002018 on #B9F0D9 ≈ 12:1; dark #A0F3D3 on #00513F ≈ 7:1).
                        // Before, the label inherited the secondary orange (#A74817) at 4.61:1 —
                        // a different hue family from the green indicator behind it.
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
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
                .padding(innerPadding),
        ) {
            NavHost(
                navController = navController,
                startDestination = Routes.RUN,
                modifier = Modifier.fillMaxSize(),
            ) {
                composable(Routes.RUN) {
                    RunScreen(
                        viewModel = runViewModel,
                        displayName = user.displayName,
                        // TODO(run-screen worker): keep this callback routed to profile/teacher;
                        // it is pushed through profile so system back lands on 我的.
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

                composable(Routes.PROFILE) {
                    val runState by runViewModel.uiState.collectAsStateWithLifecycle()
                    ProfileScreen(
                        user = user,
                        isLive = isLive,
                        profileViewModel = profileViewModel,
                        selectedTeacher = selectedTeacher,
                        savedRunCount = runState.savedRuns.size,
                        onChooseTeacher = {
                            navController.navigate(Routes.TEACHER) {
                                launchSingleTop = true
                            }
                        },
                        onOpenHistory = {
                            navController.navigate(Routes.HISTORY) {
                                launchSingleTop = true
                            }
                        },
                        onSignOut = onSignOut,
                    )
                }

                composable(Routes.TEACHER) {
                    TeacherScreen(
                        viewModel = teacherViewModel,
                        onMessage = notify,
                        onBack = { navController.popBackStack() },
                    )
                }

                composable(Routes.HISTORY) {
                    HistoryScreen(
                        viewModel = runViewModel,
                        onMessage = notify,
                        onBack = { navController.popBackStack() },
                    )
                }
            }
        }
    }
}

private object Routes {
    const val RUN = "run"
    const val PROFILE = "profile"
    const val TEACHER = "profile/teacher"
    const val HISTORY = "profile/history"
}

/**
 * N2 (smoke round 2): the snackbar was drawn at y≈1960–2130 over `run_panel`, hiding "开始定点跑" /
 * "完成" for the ~4 s it is visible. The host is lifted by the M3 navigation bar (80 dp) plus a gap,
 * so it lands above the action panel instead of on it.
 */
internal val SNACKBAR_BOTTOM_INSET = 96.dp

@Composable
private fun CampusTopBar(isLive: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column {
            Row(
                modifier = Modifier
                    .statusBarsPadding()
                    .fillMaxWidth()
                    .height(64.dp)
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = MaterialTheme.colorScheme.primary,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DirectionsRun,
                        contentDescription = null,
                        modifier = Modifier.padding(7.dp).size(20.dp),
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
                Spacer(Modifier.width(9.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = BuildLabels.APP_TITLE,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = BuildLabels.APP_SUBTITLE,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill(
                    text = if (isLive) "Live" else "本地演示",
                    containerColor = if (isLive) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (isLive) {
                        MaterialTheme.colorScheme.onTertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Hairline()
        }
    }
}

private enum class MainTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val testTag: String,
) {
    RUN(Routes.RUN, "跑步", Icons.Rounded.DirectionsRun, "tab_run"),
    PROFILE(Routes.PROFILE, "我的", Icons.Rounded.Person, "tab_profile"),
}

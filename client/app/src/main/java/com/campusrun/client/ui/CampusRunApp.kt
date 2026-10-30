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
import androidx.compose.material.icons.rounded.School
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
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
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(0) }
    val tabs = MainTab.entries

    val notify: (String) -> Unit = { message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
    }
    val openTeacherTab: () -> Unit = { selectedTabIndex = MainTab.TEACHER.ordinal }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { CampusTopBar(isLive = isLive) },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 2.dp,
            ) {
                tabs.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTabIndex == index,
                        onClick = { selectedTabIndex = index },
                        icon = {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                modifier = Modifier.size(23.dp),
                            )
                        },
                        label = { Text(tab.label) },
                        modifier = Modifier.testTag(tab.testTag),
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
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
            when (tabs[selectedTabIndex]) {
                MainTab.RUN -> RunScreen(
                    viewModel = runViewModel,
                    displayName = user.displayName,
                    onBindTeacher = openTeacherTab,
                    onMessage = notify,
                )

                MainTab.TEACHER -> TeacherScreen(
                    viewModel = teacherViewModel,
                    onMessage = notify,
                )

                MainTab.PROFILE -> ProfileScreen(
                    user = user,
                    isLive = isLive,
                    profileViewModel = profileViewModel,
                    selectedTeacher = selectedTeacher,
                    onChooseTeacher = openTeacherTab,
                    onSignOut = onSignOut,
                )
            }
        }
    }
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
    val label: String,
    val icon: ImageVector,
    val testTag: String,
) {
    RUN("跑步", Icons.Rounded.DirectionsRun, "tab_run"),
    TEACHER("老师", Icons.Rounded.School, "tab_teacher"),
    PROFILE("我的", Icons.Rounded.Person, "tab_profile"),
}

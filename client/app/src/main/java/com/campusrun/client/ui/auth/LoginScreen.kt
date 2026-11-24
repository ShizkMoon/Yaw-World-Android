package com.campusrun.client.ui.auth

import com.campusrun.client.data.diagnostics.DiagnosticsLog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.campusrun.client.data.model.AuthState
import com.campusrun.client.ui.components.StatusPill

@Composable
fun LoginScreen(
    authState: AuthState,
    errorMessage: String?,
    isLive: Boolean,
    onDemoLogin: () -> Unit,
    onLiveSignIn: (String, String) -> Unit,
    // Debug-build login prefill (test-account.json, see AppContainer.testAccount); null in
    // release and whenever the file is absent. The fields stay editable and the sign-in click
    // is never issued by this prefill.
    prefill: Pair<String, String>? = null,
) {
    val isSigningIn = authState.isBusy()
    val captchaStatus = when (authState) {
        AuthState.GeeTestRequired -> "需要验证" to "正在打开极验安全验证"
        AuthState.VerifyingCaptcha -> "正在验证" to "请在验证码窗口完成验证"
        else -> null
    }
    var account by remember { mutableStateOf(prefill?.first.orEmpty()) }
    var password by remember { mutableStateOf(prefill?.second.orEmpty()) }
    var showPassword by remember { mutableStateOf(false) }
    val canSubmit = account.isNotBlank() && password.isNotBlank() && !isSigningIn

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("login_screen"),
    ) {
        RouteBackdrop(Modifier.fillMaxSize())

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.primary,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DirectionsRun,
                        contentDescription = null,
                        modifier = Modifier.padding(9.dp).size(24.dp),
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "校园跑",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "第三方客户端",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill(
                    text = if (isLive) "Live" else "演示",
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

            Spacer(Modifier.height(64.dp))
            Text(
                text = "去跑，\n去遇见。",
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "一段路，一位带跑老师，一次好好出发。",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(46.dp))

            if (isLive) {
                LiveLoginForm(
                    account = account,
                    onAccountChange = { account = it },
                    password = password,
                    onPasswordChange = { password = it },
                    showPassword = showPassword,
                    onTogglePassword = { showPassword = !showPassword },
                    enabled = !isSigningIn,
                    onSubmit = { if (canSubmit) onLiveSignIn(account, password) },
                )
            }

            Spacer(Modifier.height(16.dp))

            if (captchaStatus != null) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                        Text(
                            text = captchaStatus.first,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            text = captchaStatus.second,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            ModeNotice(isLive = isLive)

            if (errorMessage != null) {
                Spacer(Modifier.height(12.dp))
                LoginError(message = errorMessage)
            }

            Spacer(Modifier.height(16.dp))
            // Outside the composition body on purpose: a log call in the body runs on every
            // recomposition, and this screen recomposes on each keystroke of two fields.
            LaunchedEffect(canSubmit, isSigningIn, account.length, password.length) {
                DiagnosticsLog.i(
                    "LoginScreen",
                    "render canSubmit=$canSubmit isSigningIn=$isSigningIn account=${account.length} " +
                        "pw=${password.length}",
                )
            }
            Button(
                onClick = {
                    DiagnosticsLog.i("LoginScreen", "login button clicked isLive=$isLive")
                    if (isLive) {
                        onLiveSignIn(account, password)
                    } else {
                        onDemoLogin()
                    }
                },
                enabled = if (isLive) canSubmit else !isSigningIn,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(if (isLive) "live_login" else "demo_login"),
            ) {
                if (isSigningIn) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                } else {
                    Icon(
                        imageVector = if (isLive) Icons.Rounded.Lock else Icons.Rounded.DirectionsRun,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    when {
                        isSigningIn -> when (authState) {
                            AuthState.GeeTestRequired -> "需要验证"
                            AuthState.VerifyingCaptcha -> "正在验证"
                            else -> "正在登录"
                        }

                        isLive -> "登录"
                        else -> "进入演示模式"
                    },
                )
            }

            Spacer(Modifier.height(12.dp))
            Text(
                text = "非官方项目，仅用于接口与交互验证。",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The error banner: one heading, the reason underneath.
 *
 * The reason is the mapped sentence from `ErrorMessages` (an action, a device conflict or the
 * server's code), so the line says what went wrong and what to do rather than repeating the
 * heading. `errorContainer` is M3's own error surface, and the icon carries the urgency so the
 * text does not have to.
 */
@Composable
private fun LoginError(message: String) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    text = "登录没有完成",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}

private fun AuthState.isBusy(): Boolean = when (this) {
    AuthState.SigningIn,
    AuthState.GeeTestRequired,
    AuthState.VerifyingCaptcha,
    -> true

    AuthState.SignedOut,
    is AuthState.SignedIn,
    -> false
}

@Composable
private fun LiveLoginForm(
    account: String,
    onAccountChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    showPassword: Boolean,
    onTogglePassword: () -> Unit,
    enabled: Boolean,
    onSubmit: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = account,
            onValueChange = onAccountChange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("login_account"),
            label = { Text("账号 / 学号") },
            singleLine = true,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            ),
        )
        OutlinedTextField(
            value = password,
            onValueChange = onPasswordChange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("login_password"),
            label = { Text("密码") },
            singleLine = true,
            enabled = enabled,
            visualTransformation = if (showPassword) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            trailingIcon = {
                IconButton(onClick = onTogglePassword) {
                    Icon(
                        imageVector = if (showPassword) {
                            Icons.Rounded.VisibilityOff
                        } else {
                            Icons.Rounded.Visibility
                        },
                        contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onSubmit() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            ),
        )
    }
}

@Composable
private fun ModeNotice(isLive: Boolean) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.secondary,
            )
            Spacer(Modifier.width(10.dp))
            Column {
                // One sentence, in the runner's terms. The old second line described the request
                // pipeline to whoever wrote it ("needsDecryption", "API Base URL") — a failure is
                // an error banner, and a success needs no explanation at all.
                Text(
                    text = if (isLive) "登录到学校账号" else "本地演示模式",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}

@Composable
private fun RouteBackdrop(modifier: Modifier = Modifier) {
    val lineColor = MaterialTheme.colorScheme.primary
    val dotColor = MaterialTheme.colorScheme.secondary
    Canvas(modifier = modifier) {
        val path = Path().apply {
            moveTo(size.width * 0.72f, size.height * 0.03f)
            cubicTo(
                size.width * 1.06f,
                size.height * 0.19f,
                size.width * 0.47f,
                size.height * 0.39f,
                size.width * 0.78f,
                size.height * 0.55f,
            )
            cubicTo(
                size.width * 1.03f,
                size.height * 0.68f,
                size.width * 0.55f,
                size.height * 0.82f,
                size.width * 0.9f,
                size.height * 1.04f,
            )
        }
        drawPath(
            path = path,
            color = lineColor.copy(alpha = 0.13f),
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
        )

        val dots = listOf(
            Offset(size.width * 0.79f, size.height * 0.17f),
            Offset(size.width * 0.65f, size.height * 0.47f),
            Offset(size.width * 0.74f, size.height * 0.77f),
        )
        dots.forEachIndexed { index, dot ->
            drawCircle(
                color = if (index == 1) dotColor.copy(alpha = 0.5f) else lineColor.copy(alpha = 0.24f),
                radius = if (index == 1) 6.dp.toPx() else 4.dp.toPx(),
                center = dot,
            )
        }
    }
}

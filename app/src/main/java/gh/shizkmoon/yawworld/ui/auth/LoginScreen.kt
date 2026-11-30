package gh.shizkmoon.yawworld.ui.auth

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import gh.shizkmoon.yawworld.data.auth.RememberedCredentials
import gh.shizkmoon.yawworld.data.model.AuthState

@Composable
fun LoginScreen(
    authState: AuthState,
    errorMessage: String?,
    remembered: RememberedCredentials?,
    onToggleRememberPassword: (Boolean, String, String) -> Unit,
    onLiveSignIn: (String, String, Boolean) -> Unit,
) {
    val isSigningIn = authState.isBusy()
    val captchaStatus = when (authState) {
        AuthState.GeeTestRequired -> "需要验证" to "正在打开极验安全验证"
        AuthState.VerifyingCaptcha -> "正在验证" to "请在验证码窗口完成验证"
        else -> null
    }
    // 记住密码 prefill: read once at first composition, then the fields are the user's to edit.
    var account by remember { mutableStateOf(remembered?.account ?: "") }
    var password by remember { mutableStateOf(remembered?.password ?: "") }
    // The checkbox is its own state: remembered only seeds it (and the fields) once, so a first
    // run with nothing stored can still check the box and remember what was just typed.
    var rememberChecked by remember { mutableStateOf(remembered != null) }
    var showPassword by remember { mutableStateOf(false) }
    val canSubmit = account.isNotBlank() && password.isNotBlank() && !isSigningIn

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("login_screen"),
    ) {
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
                        text = "偏航世界",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "《运动世界》第三方客户端",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(64.dp))
            WarCry()

            Spacer(Modifier.height(46.dp))

            LiveLoginForm(
                account = account,
                onAccountChange = { account = it },
                password = password,
                onPasswordChange = { password = it },
                showPassword = showPassword,
                onTogglePassword = { showPassword = !showPassword },
                rememberPassword = rememberChecked,
                onToggleRememberPassword = { checked ->
                    rememberChecked = checked
                    // Hand the current fields over: checking stores what was just typed, unchecking
                    // wipes whatever was kept (the caller owns the storage).
                    onToggleRememberPassword(checked, account, password)
                },
                enabled = !isSigningIn,
                onSubmit = { if (canSubmit) onLiveSignIn(account, password, rememberChecked) },
            )
            Spacer(Modifier.height(12.dp))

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
                    DiagnosticsLog.i("LoginScreen", "login button clicked")
                    onLiveSignIn(account, password, rememberChecked)
                },
                enabled = canSubmit,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("live_login"),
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
                        imageVector = Icons.Rounded.Lock,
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

                        else -> "登录"
                    },
                )
            }

            Spacer(Modifier.height(12.dp))
            Text(
                text = "非官方第三方客户端，仅供学习交流。",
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
    rememberPassword: Boolean,
    onToggleRememberPassword: (Boolean) -> Unit,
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
            label = { Text("账号") },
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleRememberPassword(!rememberPassword) }
                .testTag("remember_password_row"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = rememberPassword,
                onCheckedChange = { checked -> onToggleRememberPassword(checked) },
                modifier = Modifier.testTag("remember_password_checkbox"),
            )
            Text(
                text = "记住密码",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The declaration-of-war line: "您已偏航，即将为您重新规划路线" — the app's name (偏航) spoken in
 * the navigation voice, aimed at the official client (万航). Both halves render at the same size
 * (displayMedium, between the retired displayLarge headline and bodyLarge subtitle), sized down
 * just enough for the second half to hold one line. The base weight is dropped to Normal so the
 * ExtraBold on 「航」 and 「规划路线」 — the characters the slogan turns on — actually reads as
 * bold against it. No text decoration anywhere: the only underline is the hand-drawn fluorescent
 * bar, laid under each highlighted range's glyphs (right edge = left edge of the offset *after*
 * the range, i.e. the last glyph's right edge; clamped to the line when the range ends the text).
 */
@Composable
private fun WarCry() {
    val highlight = FontWeight.ExtraBold
    val glow = MaterialTheme.colorScheme.secondary

    data class Mark(val start: Int, val text: String)

    val text = "您已偏航，\n即将为您重新规划路线"
    val marks = buildList {
        val hang = text.indexOf("航")
        add(Mark(hang, "航"))
        add(Mark(text.indexOf("规划路线"), "规划路线"))
    }
    val annotated = buildAnnotatedString {
        append(text)
        marks.forEach { mark ->
            addStyle(
                SpanStyle(fontWeight = highlight),
                mark.start,
                mark.start + mark.text.length,
            )
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = annotated,
        style = MaterialTheme.typography.displayMedium.copy(
            fontSize = 28.sp,
            lineHeight = 36.sp,
            fontWeight = FontWeight.Normal,
        ),
        color = MaterialTheme.colorScheme.onBackground,
        onTextLayout = { layout = it },
        // The fluorescent bar is the only underline. getHorizontalPosition(o) is the LEFT edge of
        // the glyph at o, so the bar's right edge is the position of `end` (one past the last
        // glyph) — using `end - 1` here would shave the final character off the bar.
        modifier = Modifier.drawWithContent {
            drawContent()
            val textLayout = layout ?: return@drawWithContent
            marks.forEach { mark ->
                val start = mark.start
                val end = mark.start + mark.text.length
                for (line in textLayout.getLineForOffset(start)..textLayout.getLineForOffset(end - 1)) {
                    val left = if (line == textLayout.getLineForOffset(start)) {
                        textLayout.getHorizontalPosition(start, usePrimaryDirection = true)
                    } else {
                        textLayout.getLineLeft(line)
                    }
                    val right = when {
                        end >= text.length && line == textLayout.getLineForOffset(end - 1) ->
                            textLayout.getLineRight(line)

                        line == textLayout.getLineForOffset(end) ->
                            textLayout.getHorizontalPosition(end, usePrimaryDirection = true)

                        else -> textLayout.getLineRight(line)
                    }
                    drawRect(
                        color = glow.copy(alpha = 0.55f),
                        topLeft = Offset(left, textLayout.getLineBottom(line) - 3.dp.toPx()),
                        size = Size(right - left, 3.dp.toPx()),
                    )
                }
            }
        },
    )
}

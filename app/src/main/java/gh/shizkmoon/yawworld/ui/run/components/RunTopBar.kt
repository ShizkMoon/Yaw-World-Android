package gh.shizkmoon.yawworld.ui.run.components

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * The run page's own app bar: only the campus title.
 *
 * It replaces the shell's brand bar (product name + "第三方客户端" + a channel badge) and the header
 * line underneath it ("老师 · 校区"). The campus belongs in a title, the coach belongs on 我的, and
 * the build's channel belongs in 关于 — three facts, three places, none of them competing with the
 * map for the top of the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RunTopBar(
    campusName: String?,
) {
    TopAppBar(
        title = {
            Text(
                text = campusOf(campusName).orEmpty(),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
            )
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    )
}

/**
 * The campus half of a name, or null while no session is known.
 *
 * The server names areas "江城大学 · 东湖校区". The university is already on
 * the 我的 identity card, and the app bar is one line wide, so "江城大学 · 东湖校区" would spend most
 * of it on the constant part. A name without a separator is returned untouched.
 */
internal fun campusOf(zoneName: String?): String? {
    val name = zoneName?.takeIf { it.isNotBlank() } ?: return null
    return name.substringAfterLast(" · ").substringAfterLast("·").trim().ifBlank { name }
}

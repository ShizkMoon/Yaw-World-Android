package com.campusrun.client.ui.run.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/**
 * The run page's own app bar: the campus, and one way into the status sheet.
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
    onOpenStatus: () -> Unit,
) {
    TopAppBar(
        title = {
            Column {
                Text(
                    text = campusOf(campusName) ?: "未选择跑区",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                )
            }
        },
        actions = {
            IconButton(
                onClick = onOpenStatus,
                modifier = Modifier.testTag("run_status_more"),
            ) {
                Icon(Icons.Rounded.MoreVert, contentDescription = "跑步状态")
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
        ),
    )
}

/**
 * The campus half of a zone name, or null while no zone has resolved.
 *
 * The server and the demo asset both name areas "江城大学 · 东湖校区". The university is already on
 * the 我的 identity card, and the app bar is one line wide, so "江城大学 · 东湖校区" would spend most
 * of it on the constant part. A name without a separator is returned untouched.
 */
internal fun campusOf(zoneName: String?): String? {
    val name = zoneName?.takeIf { it.isNotBlank() } ?: return null
    return name.substringAfterLast(" · ").substringAfterLast("·").trim().ifBlank { name }
}

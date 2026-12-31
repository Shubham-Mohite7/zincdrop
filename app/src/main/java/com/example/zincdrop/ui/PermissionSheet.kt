package com.example.zincdrop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.zincdrop.permissions.PermissionSpec
import com.example.zincdrop.ui.theme.ZincPalette

data class PermissionRequestContext(
    val title: String,
    val subtitle: String,
    val permissions: List<PermissionSpec>,
    val deniedPreviously: Boolean = false,
    val onGranted: () -> Unit,
)

/**
 * Contextual, just-in-time Apple-style permission bottom sheet.
 * Presented only when the user invokes an action that requires missing permissions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionSheet(
    request: PermissionRequestContext,
    onContinue: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ZincPalette.Surface,
        contentColor = ZincPalette.LabelPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 8.dp)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(ZincPalette.SurfaceMuted),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 20.dp)
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                modifier = Modifier.size(56.dp),
                shape = CircleShape,
                color = ZincPalette.SurfaceElevated,
                border = BorderStroke(0.5.dp, ZincPalette.Hairline),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = ZincIcons.Shield,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = request.title,
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = request.subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = ZincPalette.LabelSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(22.dp))

            MonochromeCard(cornerRadius = 16.dp, backgroundColor = ZincPalette.SurfaceElevated) {
                request.permissions.forEachIndexed { idx, spec ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(ZincPalette.SurfaceMuted),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = iconForPermission(spec.permission),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = spec.title,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = spec.rationale,
                                style = MaterialTheme.typography.bodySmall,
                                color = ZincPalette.LabelSecondary,
                            )
                        }
                    }
                    if (idx < request.permissions.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 58.dp),
                            thickness = 0.5.dp,
                            color = ZincPalette.Hairline,
                        )
                    }
                }
            }

            if (request.deniedPreviously) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "If Android does not show the prompt, enable it in Settings.",
                    style = MaterialTheme.typography.labelMedium,
                    color = ZincPalette.StatusAmber,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(modifier = Modifier.height(22.dp))
            MonochromeActionButton(
                text = if (request.deniedPreviously) "Open Settings" else "Continue",
                primary = true,
                onClick = if (request.deniedPreviously) onOpenSettings else onContinue,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                TextButton(onClick = onDismiss) {
                    Text(
                        text = "Not Now",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ZincPalette.LabelSecondary,
                    )
                }
            }
        }
    }
}

private fun iconForPermission(permission: String) = when {
    permission.contains("CAMERA") -> ZincIcons.Shield
    permission.contains("LOCAL_NETWORK") -> ZincIcons.Bolt
    permission.contains("NOTIFICATION") -> ZincIcons.CheckCircle
    else -> ZincIcons.Wifi
}

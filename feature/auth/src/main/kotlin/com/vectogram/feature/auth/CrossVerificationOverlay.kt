package com.vectogram.feature.auth

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vectogram.core.design.VectogramIcons
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.design.R as DesignR
import com.vectogram.core.model.SasEmoji
import com.vectogram.core.model.VerificationState

@Composable
fun CrossVerificationOverlay(
    viewModel: AuthViewModel,
    modifier: Modifier = Modifier,
) {
    val verificationState by viewModel.verificationState.collectAsStateWithLifecycle()
    val securityState by viewModel.securityState.collectAsStateWithLifecycle()

    CrossVerificationOverlay(
        verificationState = verificationState,
        onAccept = viewModel::acceptVerification,
        onStartSas = viewModel::startSasVerification,
        onConfirmMatch = viewModel::confirmSasMatch,
        onMismatch = viewModel::mismatchSas,
        onCancel = viewModel::cancelVerification,
        onDismiss = viewModel::clearVerificationState,
        isBusy = securityState.isVerificationBusy,
        modifier = modifier,
    )
}

@Composable
fun CrossVerificationOverlay(
    verificationState: VerificationState,
    onAccept: (String) -> Unit,
    onStartSas: (String) -> Unit,
    onConfirmMatch: (String) -> Unit,
    onMismatch: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    isBusy: Boolean = false,
) {
    if (verificationState is VerificationState.Idle) return

    val colors = VectogramTheme.colors
    val activeFlowId = when (verificationState) {
        is VerificationState.Requested -> verificationState.flowId
        is VerificationState.Ready -> verificationState.flowId
        is VerificationState.ShowingSas -> verificationState.flowId
        is VerificationState.WaitingForOther -> verificationState.flowId
        VerificationState.Idle,
        VerificationState.Completed,
        is VerificationState.Cancelled,
        is VerificationState.Failed,
        -> null
    }

    val handleClose: () -> Unit = {
        if (activeFlowId != null) {
            onCancel(activeFlowId)
        } else {
            onDismiss()
        }
    }

    Dialog(
        onDismissRequest = {
            if (activeFlowId == null) onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = activeFlowId == null,
            dismissOnClickOutside = activeFlowId == null,
        ),
    ) {
        Surface(
            modifier = modifier
                .padding(horizontal = 20.dp, vertical = 24.dp)
                .widthIn(max = 420.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = colors.surface,
            tonalElevation = 4.dp,
            shadowElevation = 8.dp,
            border = if (colors.isDark) BorderStroke(1.dp, colors.divider) else null,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(colors.primaryAccent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = VectogramIcons.Lock,
                            contentDescription = null,
                            tint = colors.primaryAccent,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Text(
                        text = stringResource(DesignR.string.verify_title),
                        color = colors.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )

                    IconButton(onClick = handleClose) {
                        Icon(
                            imageVector = VectogramIcons.Close,
                            contentDescription = stringResource(DesignR.string.common_close),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                HorizontalDivider(color = colors.divider, thickness = 0.7.dp)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    when (verificationState) {
                        VerificationState.Idle -> Unit

                        is VerificationState.Requested -> {
                            RequestedVerificationContent(
                                state = verificationState,
                                isBusy = isBusy,
                                onAccept = { onAccept(verificationState.flowId) },
                                onCancel = { onCancel(verificationState.flowId) },
                            )
                        }

                        is VerificationState.Ready -> {
                            ReadyVerificationContent(
                                isBusy = isBusy,
                                onStartSas = { onStartSas(verificationState.flowId) },
                                onCancel = { onCancel(verificationState.flowId) },
                            )
                        }

                        is VerificationState.ShowingSas -> {
                            ShowingSasVerificationContent(
                                state = verificationState,
                                isBusy = isBusy,
                                onConfirmMatch = { onConfirmMatch(verificationState.flowId) },
                                onMismatch = { onMismatch(verificationState.flowId) },
                            )
                        }

                        is VerificationState.WaitingForOther -> {
                            WaitingForOtherContent(
                                onCancel = { onCancel(verificationState.flowId) },
                            )
                        }

                        VerificationState.Completed -> {
                            CompletedVerificationContent(onDone = onDismiss)
                        }

                        is VerificationState.Cancelled -> {
                            TerminalStatusContent(
                                icon = VectogramIcons.Close,
                                tint = colors.textSecondary,
                                message = stringResource(
                                    DesignR.string.verify_cancelled,
                                    verificationState.reason,
                                ),
                                onDismiss = onDismiss,
                            )
                        }

                        is VerificationState.Failed -> {
                            TerminalStatusContent(
                                icon = VectogramIcons.Info,
                                tint = colors.danger,
                                message = verificationState.message,
                                onDismiss = onDismiss,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RequestedVerificationContent(
    state: VerificationState.Requested,
    isBusy: Boolean,
    onAccept: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = VectogramTheme.colors

    if (state.isIncoming) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(colors.primaryAccent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = VectogramIcons.Lock,
                contentDescription = null,
                tint = colors.primaryAccent,
                modifier = Modifier.size(30.dp),
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = stringResource(DesignR.string.verify_incoming_title),
            color = colors.textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = stringResource(DesignR.string.verify_incoming_desc, state.otherUserId),
            color = colors.textSecondary,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
        )

        val otherDeviceId = state.otherDeviceId
        if (!otherDeviceId.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            DeviceIdPill(deviceId = otherDeviceId)
        }

        Spacer(modifier = Modifier.height(22.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.divider),
            ) {
                Text(
                    text = stringResource(DesignR.string.verify_cancel),
                    color = colors.textSecondary,
                    fontWeight = FontWeight.Medium,
                )
            }

            Button(
                onClick = onAccept,
                enabled = !isBusy,
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primaryAccent,
                    contentColor = colors.onAccent,
                ),
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.onAccent,
                    )
                } else {
                    Text(
                        text = stringResource(DesignR.string.verify_accept),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    } else {
        CircularProgressIndicator(
            modifier = Modifier.size(44.dp),
            strokeWidth = 3.dp,
            color = colors.primaryAccent,
        )

        Spacer(modifier = Modifier.height(18.dp))

        Text(
            text = stringResource(DesignR.string.verify_waiting_request),
            color = colors.textPrimary,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            lineHeight = 21.sp,
        )

        if (state.otherUserId.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = state.otherUserId,
                color = colors.textSecondary,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
            )
        }

        val otherDeviceId = state.otherDeviceId
        if (!otherDeviceId.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            DeviceIdPill(deviceId = otherDeviceId)
        }

        Spacer(modifier = Modifier.height(22.dp))

        OutlinedButton(
            onClick = onCancel,
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, colors.divider),
        ) {
            Text(
                text = stringResource(DesignR.string.verify_cancel),
                color = colors.textSecondary,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun ReadyVerificationContent(
    isBusy: Boolean,
    onStartSas: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = VectogramTheme.colors

    Box(
        modifier = Modifier
            .size(64.dp)
            .clip(CircleShape)
            .background(colors.primaryAccent.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = VectogramIcons.Ok,
            contentDescription = null,
            tint = colors.primaryAccent,
            modifier = Modifier.size(30.dp),
        )
    }

    Spacer(modifier = Modifier.height(16.dp))

    Text(
        text = stringResource(DesignR.string.verify_compare_hint),
        color = colors.textSecondary,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        textAlign = TextAlign.Center,
    )

    Spacer(modifier = Modifier.height(22.dp))

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedButton(
            onClick = onCancel,
            enabled = !isBusy,
            modifier = Modifier
                .weight(1f)
                .height(46.dp),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, colors.divider),
        ) {
            Text(
                text = stringResource(DesignR.string.verify_cancel),
                color = colors.textSecondary,
                fontWeight = FontWeight.Medium,
            )
        }

        Button(
            onClick = onStartSas,
            enabled = !isBusy,
            modifier = Modifier
                .weight(1.4f)
                .height(46.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.primaryAccent,
                contentColor = colors.onAccent,
            ),
        ) {
            if (isBusy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = colors.onAccent,
                )
            } else {
                Text(
                    text = stringResource(DesignR.string.verify_start_sas),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun ShowingSasVerificationContent(
    state: VerificationState.ShowingSas,
    isBusy: Boolean,
    onConfirmMatch: () -> Unit,
    onMismatch: () -> Unit,
) {
    val colors = VectogramTheme.colors

    Text(
        text = stringResource(DesignR.string.verify_compare_hint),
        color = colors.textSecondary,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        textAlign = TextAlign.Center,
    )

    Spacer(modifier = Modifier.height(18.dp))

    // 4 + 3 SAS Emoji Grid
    if (state.emojis.isNotEmpty()) {
        val topRow = state.emojis.take(4)
        val bottomRow = state.emojis.drop(4)

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                topRow.forEach { emoji ->
                    SasEmojiCell(
                        emoji = emoji,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (bottomRow.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (bottomRow.size == 3) 26.dp else 0.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    bottomRow.forEach { emoji ->
                        SasEmojiCell(
                            emoji = emoji,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    // Optional fallback decimals pill
    if (state.decimals.isNotEmpty()) {
        Spacer(modifier = Modifier.height(16.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(colors.codeBlockBackground)
                .border(0.8.dp, colors.divider, RoundedCornerShape(10.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = state.decimals.joinToString("  ·  "),
                color = colors.textPrimary,
                fontFamily = FontFamily.Monospace,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp,
                textAlign = TextAlign.Center,
            )
        }
    }

    Spacer(modifier = Modifier.height(22.dp))

    // Bottom "Do Not Match" & "They Match" buttons
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedButton(
            onClick = onMismatch,
            enabled = !isBusy,
            modifier = Modifier
                .weight(1f)
                .height(48.dp),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.2.dp, colors.danger.copy(alpha = 0.7f)),
        ) {
            Text(
                text = stringResource(DesignR.string.verify_do_not_match),
                color = colors.danger,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Button(
            onClick = onConfirmMatch,
            enabled = !isBusy,
            modifier = Modifier
                .weight(1f)
                .height(48.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.verifiedGreen,
                contentColor = colors.onAccent,
            ),
        ) {
            if (isBusy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = colors.onAccent,
                )
            } else {
                Text(
                    text = stringResource(DesignR.string.verify_they_match),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SasEmojiCell(
    emoji: SasEmoji,
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(0.8.dp, colors.divider),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = emoji.symbol,
                fontSize = 32.sp,
                textAlign = TextAlign.Center,
            )
            Text(
                text = emoji.description,
                color = colors.textPrimary,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WaitingForOtherContent(
    onCancel: () -> Unit,
) {
    val colors = VectogramTheme.colors

    CircularProgressIndicator(
        modifier = Modifier.size(44.dp),
        strokeWidth = 3.dp,
        color = colors.primaryAccent,
    )

    Spacer(modifier = Modifier.height(18.dp))

    Text(
        text = stringResource(DesignR.string.verify_waiting_other),
        color = colors.textPrimary,
        fontSize = 15.sp,
        textAlign = TextAlign.Center,
        lineHeight = 21.sp,
    )

    Spacer(modifier = Modifier.height(22.dp))

    OutlinedButton(
        onClick = onCancel,
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colors.divider),
    ) {
        Text(
            text = stringResource(DesignR.string.verify_cancel),
            color = colors.textSecondary,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun CompletedVerificationContent(
    onDone: () -> Unit,
) {
    val colors = VectogramTheme.colors

    Box(
        modifier = Modifier
            .size(68.dp)
            .clip(CircleShape)
            .background(colors.verifiedGreen.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = VectogramIcons.Ok,
            contentDescription = null,
            tint = colors.verifiedGreen,
            modifier = Modifier.size(34.dp),
        )
    }

    Spacer(modifier = Modifier.height(16.dp))

    Text(
        text = stringResource(DesignR.string.verify_completed),
        color = colors.textPrimary,
        fontSize = 16.sp,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        lineHeight = 22.sp,
    )

    Spacer(modifier = Modifier.height(22.dp))

    Button(
        onClick = onDone,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.verifiedGreen,
            contentColor = colors.onAccent,
        ),
    ) {
        Text(
            text = stringResource(DesignR.string.verify_done),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun TerminalStatusContent(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: androidx.compose.ui.graphics.Color,
    message: String,
    onDismiss: () -> Unit,
) {
    val colors = VectogramTheme.colors

    Box(
        modifier = Modifier
            .size(60.dp)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(28.dp),
        )
    }

    Spacer(modifier = Modifier.height(14.dp))

    Text(
        text = message,
        color = colors.textPrimary,
        fontSize = 15.sp,
        textAlign = TextAlign.Center,
        lineHeight = 21.sp,
    )

    Spacer(modifier = Modifier.height(22.dp))

    Button(
        onClick = onDismiss,
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.primaryAccent,
            contentColor = colors.onAccent,
        ),
    ) {
        Text(
            text = stringResource(DesignR.string.common_close),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun DeviceIdPill(deviceId: String) {
    val colors = VectogramTheme.colors
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(0.8.dp, colors.divider),
    ) {
        Text(
            text = deviceId,
            color = colors.textSecondary,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

package com.vectogram.feature.chats

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.vectogram.core.design.VectogramIcons
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.design.R as DesignR
import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPack

/**
 * Telegram Sticker Pack discovery & management screen:
 * enter a `t.me/addstickers/...` URL or pack short name to fetch packs live from
 * Telegram servers, preview stickers in a 4-column grid, and add or remove packs.
 */
@Composable
fun StickerPacksManageScreen(
    viewModel: ChatsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = VectogramTheme.colors

    Scaffold(
        modifier = modifier,
        containerColor = colors.surfaceElevated,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.topBarBackground)
                    .statusBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = VectogramIcons.Back,
                            contentDescription = stringResource(DesignR.string.common_back),
                            tint = colors.topBarContent,
                            modifier = Modifier.size(23.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(DesignR.string.stickers_manage_title),
                        color = colors.topBarContent,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = viewModel::syncStickerPacks) {
                        Icon(
                            imageVector = VectogramIcons.Refresh,
                            contentDescription = stringResource(DesignR.string.common_retry),
                            tint = colors.topBarContent,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            if (!uiState.errorMessage.isNullOrBlank()) {
                item(key = "stickers_error") {
                    ErrorNoticeStrip(
                        message = uiState.errorMessage.orEmpty(),
                        onDismiss = viewModel::clearError,
                    )
                }
            }

            // Live Telegram discovery input card
            item(key = "sticker_discovery_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .padding(16.dp),
                ) {
                    Text(
                        text = stringResource(DesignR.string.stickers_import_title),
                        color = colors.primaryAccent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = uiState.stickerQuery,
                            onValueChange = viewModel::onStickerQueryChange,
                            placeholder = {
                                Text(
                                    text = stringResource(DesignR.string.stickers_import_hint),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = { viewModel.discoverStickerPack() },
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.primaryAccent,
                                unfocusedBorderColor = colors.divider,
                                focusedTextColor = colors.textPrimary,
                                unfocusedTextColor = colors.textPrimary,
                                cursorColor = colors.primaryAccent,
                            ),
                            modifier = Modifier.weight(1f),
                        )

                        Button(
                            onClick = { viewModel.discoverStickerPack() },
                            enabled = uiState.stickerQuery.isNotBlank() &&
                                uiState.stickerDiscovery !is StickerPackDiscoveryUiState.Loading,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primaryAccent,
                                contentColor = colors.onAccent,
                            ),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                        ) {
                            Text(
                                text = stringResource(DesignR.string.stickers_import_action),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    when (val discovery = uiState.stickerDiscovery) {
                        is StickerPackDiscoveryUiState.Idle -> Unit
                        is StickerPackDiscoveryUiState.Loading -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.surfaceElevated)
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.5.dp,
                                    color = colors.primaryAccent,
                                )
                                Text(
                                    text = stringResource(DesignR.string.stickers_discovering),
                                    color = colors.textSecondary,
                                    fontSize = 14.sp,
                                )
                            }
                        }
                        is StickerPackDiscoveryUiState.UnsupportedFormat -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.danger.copy(alpha = 0.10f))
                                    .padding(14.dp),
                            ) {
                                Text(
                                    text = stringResource(DesignR.string.stickers_unsupported_tgs_title),
                                    color = colors.danger,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                val label = discovery.title?.takeIf { it.isNotBlank() } ?: discovery.query
                                if (label.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = label,
                                        color = colors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(DesignR.string.stickers_unsupported_tgs_desc),
                                    color = colors.textSecondary,
                                    fontSize = 12.5.sp,
                                    lineHeight = 18.sp,
                                )
                            }
                        }
                        is StickerPackDiscoveryUiState.NotFound -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.warningBannerBg)
                                    .padding(14.dp),
                            ) {
                                Text(
                                    text = stringResource(DesignR.string.stickers_not_found, discovery.query),
                                    color = colors.warningBannerText,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (discovery.reason.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = discovery.reason,
                                        color = colors.warningBannerText.copy(alpha = 0.85f),
                                        fontSize = 12.sp,
                                    )
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                TextButton(
                                    onClick = { viewModel.discoverStickerPack(discovery.query) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = stringResource(DesignR.string.common_retry),
                                        color = colors.primaryAccent,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                        is StickerPackDiscoveryUiState.Found -> {
                            val pack = discovery.pack
                            val isSaved = uiState.savedStickerPacks.any {
                                it.shortName.equals(pack.shortName, ignoreCase = true)
                            } || pack.isSaved
                            DiscoveredStickerPackPreview(
                                pack = pack,
                                isSaved = isSaved,
                                isSaving = uiState.isSavingStickerPack,
                                resolveModel = viewModel::resolveStickerImageModel,
                                onAdd = { viewModel.saveStickerPack(pack) },
                                onRemove = { viewModel.removeStickerPack(pack.shortName) },
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // Saved sticker packs header + list
            item(key = "saved_packs_header") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp),
                ) {
                    Text(
                        text = stringResource(DesignR.string.stickers_pack_saved),
                        color = colors.primaryAccent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (uiState.savedStickerPacks.isEmpty()) {
                item(key = "saved_packs_empty") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surface)
                            .padding(horizontal = 28.dp, vertical = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = VectogramIcons.StickerFold,
                            contentDescription = null,
                            tint = colors.textHint,
                            modifier = Modifier.size(44.dp),
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(DesignR.string.stickers_empty),
                            color = colors.textSecondary,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            lineHeight = 20.sp,
                        )
                    }
                }
            } else {
                items(
                    items = uiState.savedStickerPacks,
                    key = { "saved_pack_${it.shortName}" },
                ) { pack ->
                    SavedStickerPackRow(
                        pack = pack,
                        isBusy = uiState.isSavingStickerPack,
                        resolveModel = viewModel::resolveStickerImageModel,
                        onRemove = { viewModel.removeStickerPack(pack.shortName) },
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
                }
            }
        }
    }
}

@Composable
private fun DiscoveredStickerPackPreview(
    pack: StickerPack,
    isSaved: Boolean,
    isSaving: Boolean,
    resolveModel: (StickerItem) -> String?,
    onAdd: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = VectogramTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceElevated)
            .border(1.dp, colors.divider, RoundedCornerShape(14.dp))
            .padding(14.dp),
    ) {
        Text(
            text = pack.title.ifBlank { pack.shortName },
            color = colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = stringResource(DesignR.string.stickers_pack_from_telegram, pack.shortName),
            color = colors.textSecondary,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        if (pack.stickers.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            StickerPreviewGrid(
                stickers = pack.stickers,
                resolveModel = resolveModel,
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (isSaved) {
            OutlinedButton(
                onClick = onRemove,
                enabled = !isSaving,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(DesignR.string.stickers_remove_pack),
                    color = colors.danger,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        } else {
            Button(
                onClick = onAdd,
                enabled = !isSaving,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primaryAccent,
                    contentColor = colors.onAccent,
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(DesignR.string.stickers_add_pack, pack.stickers.size),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun SavedStickerPackRow(
    pack: StickerPack,
    isBusy: Boolean,
    resolveModel: (StickerItem) -> String?,
    onRemove: () -> Unit,
) {
    val colors = VectogramTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = pack.title.ifBlank { pack.shortName },
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(DesignR.string.stickers_pack_from_telegram, pack.shortName),
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            TextButton(
                onClick = onRemove,
                enabled = !isBusy,
            ) {
                Icon(
                    imageVector = VectogramIcons.Delete,
                    contentDescription = stringResource(DesignR.string.stickers_remove_pack),
                    tint = colors.danger,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(DesignR.string.stickers_remove_pack),
                    color = colors.danger,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        if (pack.stickers.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            StickerPreviewGrid(
                stickers = pack.stickers.take(4),
                resolveModel = resolveModel,
            )
        }
    }
}

@Composable
private fun StickerPreviewGrid(
    stickers: List<StickerItem>,
    resolveModel: (StickerItem) -> String?,
) {
    val colors = VectogramTheme.colors
    val rows = stickers.chunked(4)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { sticker ->
                    val imageModel = resolveModel(sticker)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surface),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!imageModel.isNullOrBlank()) {
                            AsyncImage(
                                model = imageModel,
                                contentDescription = sticker.body,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(6.dp),
                            )
                        } else {
                            Text(
                                text = sticker.emoji.ifBlank { "🙂" },
                                fontSize = 28.sp,
                            )
                        }
                    }
                }
                repeat(4 - rowItems.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

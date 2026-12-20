package com.vectogram.core.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import top.yukonga.miuix.kmp.basic.Switch
import kotlin.math.abs

private val TelegramAvatarGradients = listOf(
    listOf(Color(0xFFFF885E), Color(0xFFFF516A)),
    listOf(Color(0xFFFFCD6A), Color(0xFFFFA85C)),
    listOf(Color(0xFF82B1FF), Color(0xFF665FFF)),
    listOf(Color(0xFFA0DE7E), Color(0xFF54CB68)),
    listOf(Color(0xFF53EDD6), Color(0xFF28C9B7)),
    listOf(Color(0xFF72D5FD), Color(0xFF2A9EF1)),
    listOf(Color(0xFFE0A2F3), Color(0xFFD669ED)),
)

/**
 * Telegram Android 12.1.1 classic circular gradient avatar with initials fallback.
 */
@Composable
fun TelegramAvatar(
    name: String,
    seed: String,
    avatarUrl: String?,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    isSavedMessages: Boolean = false,
) {
    val palette = TelegramAvatarGradients[abs(seed.hashCode()) % TelegramAvatarGradients.size]
    val initials = remember(name) { rememberInitials(name) }
    val normalizedUrl = avatarUrl?.takeIf { it.isNotBlank() }
    val context = LocalContext.current
    val imageRequest = remember(context, normalizedUrl) {
        normalizedUrl?.let { url ->
            ImageRequest.Builder(context)
                .data(url)
                .crossfade(false)
                .memoryCacheKey(url)
                .diskCacheKey(url)
                .placeholderMemoryCacheKey(url)
                .build()
        }
    }
    var imageLoaded by remember(normalizedUrl) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(
                if (isSavedMessages) {
                    Brush.verticalGradient(listOf(Color(0xFF66B9F8), Color(0xFF3390EC)))
                } else {
                    Brush.verticalGradient(palette)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (isSavedMessages) {
            androidx.compose.material3.Icon(
                imageVector = VectogramIcons.FavoritesFilled,
                contentDescription = name,
                tint = Color.White,
                modifier = Modifier.size(size * 0.48f),
            )
        } else {
            if (!imageLoaded) {
                Text(
                    text = initials,
                    color = Color.White,
                    fontSize = (size.value * 0.38f).sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (imageRequest != null) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = name,
                    contentScale = ContentScale.Crop,
                    onSuccess = { imageLoaded = true },
                    onError = { imageLoaded = false },
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
    }
}

private fun rememberInitials(name: String): String {
    val cleaned = name.trim().removePrefix("@")
    if (cleaned.isEmpty()) return "?"
    val parts = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
    return if (parts.size >= 2) {
        "${parts[0].first().uppercaseChar()}${parts[1].first().uppercaseChar()}"
    } else {
        cleaned.take(2).uppercase()
    }
}

/**
 * Pruned Miuix Switch wrapper aligned with Vectogram theme colors.
 */
@Composable
fun VectogramSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
    )
}

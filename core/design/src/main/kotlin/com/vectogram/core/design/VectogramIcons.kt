package com.vectogram.core.design

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.outlined.Face
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Add
import top.yukonga.miuix.kmp.icon.extended.AddCircle
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.Close
import top.yukonga.miuix.kmp.icon.extended.Contacts
import top.yukonga.miuix.kmp.icon.extended.Copy
import top.yukonga.miuix.kmp.icon.extended.Create
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Download
import top.yukonga.miuix.kmp.icon.extended.Edit
import top.yukonga.miuix.kmp.icon.extended.Favorites
import top.yukonga.miuix.kmp.icon.extended.FavoritesFill
import top.yukonga.miuix.kmp.icon.extended.File
import top.yukonga.miuix.kmp.icon.extended.Forward
import top.yukonga.miuix.kmp.icon.extended.Image
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Link
import top.yukonga.miuix.kmp.icon.extended.Lock
import top.yukonga.miuix.kmp.icon.extended.Messages
import top.yukonga.miuix.kmp.icon.extended.Mic
import top.yukonga.miuix.kmp.icon.extended.More
import top.yukonga.miuix.kmp.icon.extended.Ok
import top.yukonga.miuix.kmp.icon.extended.Pause
import top.yukonga.miuix.kmp.icon.extended.Photos
import top.yukonga.miuix.kmp.icon.extended.Pin
import top.yukonga.miuix.kmp.icon.extended.Play
import top.yukonga.miuix.kmp.icon.extended.Recent
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.Reply
import top.yukonga.miuix.kmp.icon.extended.Search
import top.yukonga.miuix.kmp.icon.extended.Send
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.icon.extended.Share
import top.yukonga.miuix.kmp.icon.extended.Theme
import top.yukonga.miuix.kmp.icon.extended.Translate
import top.yukonga.miuix.kmp.icon.extended.Unlock
import top.yukonga.miuix.kmp.icon.extended.Unpin
import top.yukonga.miuix.kmp.icon.extended.VolumeOff
import top.yukonga.miuix.kmp.icon.extended.VolumeUp

/**
 * Pruned icon facade: references ONLY the exact Miuix Regular icons needed by Vectogram
 * plus minimal custom Telegram-style vectors (paperclip, double-check, sticker badge),
 * allowing R8 to strip all unused Miuix icon classes in release builds.
 */
object VectogramIcons {
    val Menu: ImageVector get() = Icons.Filled.Menu
    val Back: ImageVector get() = MiuixIcons.Regular.Back
    val Close: ImageVector get() = MiuixIcons.Regular.Close
    val Search: ImageVector get() = MiuixIcons.Regular.Search
    val Send: ImageVector get() = MiuixIcons.Regular.Send
    val Settings: ImageVector get() = MiuixIcons.Regular.Settings
    val More: ImageVector get() = MiuixIcons.Regular.More
    val Edit: ImageVector get() = MiuixIcons.Regular.Edit
    val ComposePencil: ImageVector get() = MiuixIcons.Regular.Create
    val Reply: ImageVector get() = MiuixIcons.Regular.Reply
    val Forward: ImageVector get() = MiuixIcons.Regular.Forward
    val Copy: ImageVector get() = MiuixIcons.Regular.Copy
    val Delete: ImageVector get() = MiuixIcons.Regular.Delete
    val Download: ImageVector get() = MiuixIcons.Regular.Download
    val File: ImageVector get() = MiuixIcons.Regular.File
    val Image: ImageVector get() = MiuixIcons.Regular.Image
    val Camera: ImageVector get() = MiuixIcons.Regular.Photos
    val Mic: ImageVector get() = MiuixIcons.Regular.Mic
    val Lock: ImageVector get() = MiuixIcons.Regular.Lock
    val Unlock: ImageVector get() = MiuixIcons.Regular.Unlock
    val Check: ImageVector get() = Icons.Filled.Check
    val Ok: ImageVector get() = MiuixIcons.Regular.Ok
    val Pin: ImageVector get() = MiuixIcons.Regular.Pin
    val Unpin: ImageVector get() = MiuixIcons.Regular.Unpin
    val VolumeOff: ImageVector get() = MiuixIcons.Regular.VolumeOff
    val VolumeUp: ImageVector get() = MiuixIcons.Regular.VolumeUp
    val Contacts: ImageVector get() = MiuixIcons.Regular.Contacts
    val Messages: ImageVector get() = MiuixIcons.Regular.Messages
    val Favorites: ImageVector get() = MiuixIcons.Regular.Favorites
    val FavoritesFilled: ImageVector get() = MiuixIcons.Regular.FavoritesFill
    val Add: ImageVector get() = MiuixIcons.Regular.Add
    val AddCircle: ImageVector get() = MiuixIcons.Regular.AddCircle
    val Link: ImageVector get() = MiuixIcons.Regular.Link
    val Info: ImageVector get() = MiuixIcons.Regular.Info
    val Share: ImageVector get() = MiuixIcons.Regular.Share
    val Theme: ImageVector get() = MiuixIcons.Regular.Theme
    val Translate: ImageVector get() = MiuixIcons.Regular.Translate
    val Refresh: ImageVector get() = MiuixIcons.Regular.Refresh
    val Play: ImageVector get() = MiuixIcons.Regular.Play
    val Pause: ImageVector get() = MiuixIcons.Regular.Pause
    val Recent: ImageVector get() = MiuixIcons.Regular.Recent
    val ChevronForward: ImageVector get() = MiuixIcons.Regular.ChevronForward
    val Emoji: ImageVector get() = Icons.Outlined.Face

    val AttachPaperclip: ImageVector by lazy {
        ImageVector.Builder(
            name = "AttachPaperclip",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(16.5f, 6.5f)
                lineTo(8.2f, 14.8f)
                curveTo(7.1f, 15.9f, 7.1f, 17.7f, 8.2f, 18.8f)
                curveTo(9.3f, 19.9f, 11.1f, 19.9f, 12.2f, 18.8f)
                lineTo(20.1f, 10.9f)
                curveTo(22.0f, 9.0f, 22.0f, 5.9f, 20.1f, 4.0f)
                curveTo(18.2f, 2.1f, 15.1f, 2.1f, 13.2f, 4.0f)
                lineTo(5.1f, 12.1f)
                curveTo(2.6f, 14.6f, 2.6f, 18.6f, 5.1f, 21.1f)
                curveTo(7.6f, 23.6f, 11.6f, 23.6f, 14.1f, 21.1f)
                lineTo(19.5f, 15.7f)
            }
        }.build()
    }

    val DoubleCheck: ImageVector by lazy {
        ImageVector.Builder(
            name = "DoubleCheck",
            defaultWidth = 18.dp,
            defaultHeight = 18.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.0f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(2.5f, 12.5f)
                lineTo(7.0f, 17.0f)
                lineTo(16.5f, 7.5f)
                moveTo(11.5f, 17.0f)
                lineTo(21.0f, 7.5f)
            }
        }.build()
    }

    val StickerFold: ImageVector by lazy {
        ImageVector.Builder(
            name = "StickerFold",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(6f, 3f)
                horizontalLineTo(18f)
                curveTo(19.66f, 3f, 21f, 4.34f, 21f, 6f)
                verticalLineTo(14f)
                lineTo(14f, 21f)
                horizontalLineTo(6f)
                curveTo(4.34f, 21f, 3f, 19.66f, 3f, 18f)
                verticalLineTo(6f)
                curveTo(3f, 4.34f, 4.34f, 3f, 6f, 3f)
                close()
                moveTo(14f, 21f)
                verticalLineTo(16f)
                curveTo(14f, 14.9f, 14.9f, 14f, 16f, 14f)
                horizontalLineTo(21f)
            }
        }.build()
    }

    val Keyboard: ImageVector by lazy {
        ImageVector.Builder(
            name = "Keyboard",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Outer rounded rectangle
                moveTo(4f, 6f)
                horizontalLineTo(20f)
                curveTo(21.1f, 6f, 22f, 6.9f, 22f, 8f)
                verticalLineTo(16f)
                curveTo(22f, 17.1f, 21.1f, 18f, 20f, 18f)
                horizontalLineTo(4f)
                curveTo(2.9f, 18f, 2f, 17.1f, 2f, 16f)
                verticalLineTo(8f)
                curveTo(2f, 6.9f, 2.9f, 6f, 4f, 6f)
                close()
                // Top row keys
                moveTo(6f, 9.8f)
                horizontalLineTo(7f)
                moveTo(10f, 9.8f)
                horizontalLineTo(11f)
                moveTo(14f, 9.8f)
                horizontalLineTo(15f)
                moveTo(17.5f, 9.8f)
                horizontalLineTo(18.5f)
                // Middle row keys
                moveTo(6.8f, 12.6f)
                horizontalLineTo(7.8f)
                moveTo(10.8f, 12.6f)
                horizontalLineTo(11.8f)
                moveTo(14.8f, 12.6f)
                horizontalLineTo(15.8f)
                // Space bar
                moveTo(8f, 15.3f)
                horizontalLineTo(16f)
            }
        }.build()
    }
}

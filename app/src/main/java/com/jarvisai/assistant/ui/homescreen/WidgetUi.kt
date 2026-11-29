package com.jarvisai.assistant.ui.homescreen

import android.annotation.SuppressLint
import android.content.Context
import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle

/**
 * Shared day/night color tokens and compact layout helpers for Agentra's Glance home widgets.
 */
@SuppressLint("RestrictedApi")
internal object WidgetUi {
    val bgOuter = ColorProvider(day = Color(0xFFF6F8FC), night = Color(0xFF0E1219))
    val bgCard = ColorProvider(day = Color(0xFFFFFFFF), night = Color(0xFF171D28))
    val bgTile = ColorProvider(day = Color(0xFFEDF2FA), night = Color(0xFF1E2634))
    val textPrimary = ColorProvider(day = Color(0xFF111827), night = Color(0xFFF3F4F6))
    val textSecondary = ColorProvider(day = Color(0xFF6B7280), night = Color(0xFF9CA3AF))
    val accentBlue = ColorProvider(day = Color(0xFF2563EB), night = Color(0xFF60A5FA))
    val statusGreen = ColorProvider(day = Color(0xFF16A34A), night = Color(0xFF34D399))
    val statusAmber = ColorProvider(day = Color(0xFFD97706), night = Color(0xFFFBBF24))

    @Composable
    fun HeaderRow(
        title: String,
        @DrawableRes iconRes: Int,
        trailingActionIcon: Int? = null,
        trailingContentDesc: String = "",
        onTrailingClick: Action? = null,
        onHeaderClick: Action? = null
    ) {
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .then(if (onHeaderClick != null) GlanceModifier.clickable(onHeaderClick) else GlanceModifier)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                provider = ImageProvider(iconRes),
                contentDescription = null,
                colorFilter = ColorFilter.tint(accentBlue),
                modifier = GlanceModifier.size(16.dp)
            )
            Spacer(GlanceModifier.width(6.dp))
            Text(
                text = title,
                style = TextStyle(
                    color = textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight()
            )
            if (trailingActionIcon != null && onTrailingClick != null) {
                Box(
                    modifier = GlanceModifier
                        .size(28.dp)
                        .cornerRadius(8.dp)
                        .background(bgTile)
                        .clickable(onTrailingClick),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(trailingActionIcon),
                        contentDescription = trailingContentDesc,
                        colorFilter = ColorFilter.tint(textSecondary),
                        modifier = GlanceModifier.size(15.dp)
                    )
                }
            }
        }
    }

    @Composable
    fun TintedIcon(@DrawableRes resId: Int, tint: androidx.glance.unit.ColorProvider = accentBlue, size: Dp = 18.dp, desc: String? = null) {
        Image(
            provider = ImageProvider(resId),
            contentDescription = desc,
            colorFilter = ColorFilter.tint(tint),
            modifier = GlanceModifier.size(size)
        )
    }

    fun shortTime(context: Context, ms: Long): String {
        if (ms <= 0L) return ""
        return DateUtils.getRelativeTimeSpanString(
            ms,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE
        ).toString()
    }
}

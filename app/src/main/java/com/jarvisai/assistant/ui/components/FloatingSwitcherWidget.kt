package com.jarvisai.assistant.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoAwesomeMosaic
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

data class SwitcherDestination(
    val id: String,
    val label: String,
    val icon: ImageVector
)

val DefaultSwitcherItems = listOf(
    SwitcherDestination("home", "AI Chat", Icons.AutoMirrored.Outlined.Chat),
    SwitcherDestination("ide", "Sora IDE", Icons.Outlined.Code),
    SwitcherDestination("browser", "Browser", Icons.Outlined.Language),
    SwitcherDestination("terminal", "Terminal", Icons.Outlined.Terminal),
    SwitcherDestination("files", "Files", Icons.Outlined.FolderOpen),
    SwitcherDestination("notes", "Notes", Icons.Outlined.EditNote),
    SwitcherDestination("voice", "Voice Mode", Icons.Outlined.Mic),
    SwitcherDestination("run_manager", "Runs", Icons.Outlined.PlayCircle),
    SwitcherDestination("private_space", "Private Space", Icons.Outlined.Shield),
    SwitcherDestination("network", "Network Interceptor", Icons.Outlined.NetworkCheck)
)

val PageOverviewPillIcon: ImageVector get() = Icons.Outlined.AutoAwesomeMosaic

val FloatingSwitcherHandleIcons: List<Pair<String, ImageVector>> = listOf(
    "grid" to Icons.Outlined.GridView,
    "apps" to Icons.Outlined.Apps,
    "dashboard" to Icons.Outlined.Dashboard,
    "widgets" to Icons.Outlined.Widgets,
    "layers" to Icons.Outlined.Layers,
    "hub" to Icons.Outlined.Hub,
    "drag" to Icons.Outlined.DragIndicator,
    "spark" to Icons.Outlined.AutoAwesome
)

fun floatingSwitcherHandleIcon(id: String): ImageVector =
    FloatingSwitcherHandleIcons.firstOrNull { it.first == id }?.second ?: FloatingSwitcherHandleIcons.first().second

/**
 * AntiGem-style sleek floating workspace switcher dock.
 * - Collapsed: Compact matte circular floating button with `<` / `>` chevron resting cleanly near screen edge.
 * - Expanded: Smoothly unrolls inline into a rounded horizontal icon pill dock (horizontally scrollable when needed)
 *   with a subtle indigo/theme ring highlighting the active workspace and a pinned collapse chevron.
 * - Dragging: Freely draggable vertically & horizontally with smooth magnetic left/right edge snapping.
 * - Tap outside or press Back to collapse cleanly without any full-screen dark modal scrim.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FloatingSwitcherWidget(
    activeScreen: String,
    onNavigate: (String) -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    items: List<SwitcherDestination> = DefaultSwitcherItems,
    pillScale: Float = 1f,
    tapOpensOverview: Boolean = false,
    onOpenOverview: () -> Unit = {}
) {
    val themeColors = com.example.ui.theme.JarvisTheme.colors
    val netcapActive by com.jarvisai.assistant.data.netcap.NetcapFeature.active.collectAsState()
    val visibleItems = remember(items, netcapActive) {
        if (netcapActive) items else items.filter { it.id != "network" }
    }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val clampedScale = pillScale.coerceIn(0.75f, 1.30f)

    var isExpanded by remember { mutableStateOf(false) }
    var isVertical by remember { mutableStateOf(false) }

    var offsetYRatio by remember { mutableFloatStateOf(0.46f) }
    var isAnchorRight by remember { mutableStateOf(true) }

    var isDragging by remember { mutableStateOf(false) }
    var snapAnimActive by remember { mutableStateOf(false) }
    var dragXPx by remember { mutableFloatStateOf(0f) }
    var dragYPx by remember { mutableFloatStateOf(0f) }
    var widgetSize by remember { mutableStateOf(IntSize.Zero) }
    var lastTapTime by remember { mutableLongStateOf(0L) }

    // Settle snap animation shortly after drag release so expand/collapse hugs the edge with zero jitter
    LaunchedEffect(snapAnimActive) {
        if (snapAnimActive) {
            delay(380L)
            snapAnimActive = false
        }
    }

    // Back button cleanly collapses the floating pill dock
    BackHandler(enabled = isExpanded) {
        isExpanded = false
    }

    // Matte AntiGem-inspired floating surface colors (theme-aware for both dark & light palettes)
    val dockContainerColor = if (themeColors.isDark) {
        lerp(themeColors.surfaceElevated, Color(0xFF181B24), 0.35f).copy(alpha = 0.96f)
    } else {
        themeColors.surface.copy(alpha = 0.97f)
    }
    val dockBorderColor = if (themeColors.isDark) {
        themeColors.border.copy(alpha = 0.95f)
    } else {
        themeColors.border
    }
    val activeAccent = if (themeColors.isDark) {
        lerp(themeColors.primary, Color(0xFF818CF8), 0.45f)
    } else {
        themeColors.primary
    }
    val activeItemBg = activeAccent.copy(alpha = if (themeColors.isDark) 0.22f else 0.14f)
    val activeItemBorder = activeAccent.copy(alpha = if (themeColors.isDark) 0.72f else 0.60f)
    val activeIconTint = if (themeColors.isDark) Color(0xFFE0E7FF) else themeColors.primary
    val inactiveIconTint = if (themeColors.isDark) {
        themeColors.textPrimary.copy(alpha = 0.80f)
    } else {
        themeColors.textSecondary
    }
    val chevronTint = if (themeColors.isDark) {
        themeColors.textPrimary.copy(alpha = 0.88f)
    } else {
        themeColors.textPrimary
    }

    val collapsedSizeDp = (46f * clampedScale).dp.coerceIn(44.dp, 58.dp)
    val itemTouchSizeDp = (44f * clampedScale).dp.coerceIn(42.dp, 52.dp)
    val itemVisualSizeDp = (38f * clampedScale).dp.coerceIn(34.dp, 46.dp)
    val iconSizeDp = (20f * clampedScale).dp.coerceIn(18.dp, 24.dp)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .zIndex(999f)
            .testTag("floating_switcher_widget")
    ) {
        val edgeMarginDp = 10.dp
        val edgeMarginPx = with(density) { edgeMarginDp.toPx() }
        val minYPx = with(density) { 12.dp.toPx() }

        val parentWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(100f)
        val parentHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(200f)
        val fallbackWidthPx = with(density) { collapsedSizeDp.toPx() }
        val fallbackHeightPx = with(density) { collapsedSizeDp.toPx() }
        val measuredWidthPx = if (widgetSize.width > 0) widgetSize.width.toFloat() else fallbackWidthPx
        val measuredHeightPx = if (widgetSize.height > 0) widgetSize.height.toFloat() else fallbackHeightPx

        val minXPx = edgeMarginPx
        val maxXPx = (parentWidthPx - measuredWidthPx - edgeMarginPx).coerceAtLeast(minXPx)
        val maxYPx = (parentHeightPx - measuredHeightPx - minYPx).coerceAtLeast(minYPx)

        val anchoredX = if (isAnchorRight) maxXPx else minXPx
        val anchoredY = (parentHeightPx * offsetYRatio).coerceIn(minYPx, maxYPx)

        val targetOffset = if (isDragging) {
            IntOffset(
                x = dragXPx.coerceIn(minXPx, maxXPx).roundToInt(),
                y = dragYPx.coerceIn(minYPx, maxYPx).roundToInt()
            )
        } else {
            IntOffset(
                x = anchoredX.roundToInt(),
                y = anchoredY.roundToInt()
            )
        }

        val animatedOffset by animateIntOffsetAsState(
            targetValue = targetOffset,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = if (isDragging) 10_000f else Spring.StiffnessMediumLow
            ),
            label = "floating_switcher_offset"
        )

        val currentAnchoredXState = rememberUpdatedState(anchoredX)
        val currentAnchoredYState = rememberUpdatedState(anchoredY)
        val currentMinXPxState = rememberUpdatedState(minXPx)
        val currentMaxXPxState = rememberUpdatedState(maxXPx)
        val currentMaxYPxState = rememberUpdatedState(maxYPx)
        val currentMinYPxState = rememberUpdatedState(minYPx)
        val currentParentHeightState = rememberUpdatedState(parentHeightPx)
        val currentParentWidthState = rememberUpdatedState(parentWidthPx)
        val currentMeasuredWidthState = rememberUpdatedState(measuredWidthPx)

        // Transparent tap-outside dismiss layer (keeps chat fully visible with zero dark overlay)
        if (isExpanded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { isExpanded = false }
                    )
                    .testTag("floating_switcher_dismiss_backdrop")
            )
        }

        val maxHorizontalPillWidth = (maxWidth - edgeMarginDp * 2).coerceAtLeast(180.dp)
        val maxVerticalPillHeight = (maxHeight - 24.dp).coerceAtLeast(220.dp)

        Box(
            modifier = Modifier
                .offset {
                    when {
                        isDragging -> targetOffset
                        snapAnimActive -> animatedOffset
                        else -> IntOffset(
                            x = anchoredX.roundToInt(),
                            y = animatedOffset.y
                        )
                    }
                }
                .onSizeChanged { widgetSize = it }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = {
                            snapAnimActive = false
                            isDragging = true
                            dragXPx = currentAnchoredXState.value
                            dragYPx = currentAnchoredYState.value
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            dragXPx = (dragXPx + dragAmount.x).coerceIn(
                                currentMinXPxState.value,
                                currentMaxXPxState.value
                            )
                            dragYPx = (dragYPx + dragAmount.y).coerceIn(
                                currentMinYPxState.value,
                                currentMaxYPxState.value
                            )
                        },
                        onDragEnd = {
                            val centerX = dragXPx + (currentMeasuredWidthState.value / 2f)
                            isAnchorRight = centerX >= (currentParentWidthState.value / 2f)
                            offsetYRatio = (dragYPx / currentParentHeightState.value).coerceIn(0.02f, 0.92f)
                            isDragging = false
                            snapAnimActive = true
                        },
                        onDragCancel = {
                            offsetYRatio = (dragYPx / currentParentHeightState.value).coerceIn(0.02f, 0.92f)
                            isDragging = false
                            snapAnimActive = true
                        }
                    )
                }
        ) {
            val dockShape = if (!isExpanded) CircleShape else RoundedCornerShape(percent = 50)

            Surface(
                shape = dockShape,
                color = dockContainerColor,
                border = BorderStroke(1.dp, dockBorderColor),
                shadowElevation = if (isExpanded) 12.dp else 8.dp,
                tonalElevation = 0.dp,
                modifier = Modifier.animateContentSize(
                    animationSpec = spring(
                        dampingRatio = 0.86f,
                        stiffness = Spring.StiffnessMedium
                    )
                )
            ) {
                AnimatedContent(
                    targetState = isExpanded,
                    transitionSpec = {
                        (fadeIn(animationSpec = tween(160)) togetherWith fadeOut(animationSpec = tween(110)))
                            .using(SizeTransform(clip = false))
                    },
                    label = "floating_switcher_content"
                ) { expanded ->
                    if (!expanded) {
                        // --- COLLAPSED: SLEEK ANTIGEM CIRCULAR CHEVRON BUTTON ---
                        Box(
                            modifier = Modifier
                                .size(collapsedSizeDp)
                                .clip(CircleShape)
                                .combinedClickable(
                                    onClick = {
                                        val now = System.currentTimeMillis()
                                        if (now - lastTapTime < 300L) {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onNavigateBack()
                                        } else {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            if (tapOpensOverview) onOpenOverview() else isExpanded = true
                                        }
                                        lastTapTime = now
                                    },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        isVertical = !isVertical
                                        isExpanded = true
                                    }
                                )
                                .testTag("floating_switcher_toggle"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isAnchorRight) Icons.Default.ChevronLeft else Icons.Default.ChevronRight,
                                contentDescription = "Open workspace switcher",
                                tint = chevronTint,
                                modifier = Modifier.size((22f * clampedScale).dp.coerceIn(20.dp, 26.dp))
                            )
                        }
                    } else if (isVertical) {
                        // --- EXPANDED VERTICAL PILL (optional via long-press) ---
                        val vScroll = rememberScrollState()
                        Column(
                            modifier = Modifier
                                .heightIn(max = maxVerticalPillHeight)
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .verticalScroll(vScroll),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                visibleItems.forEach { dest ->
                                    WorkspaceDockIconItem(
                                        destination = dest,
                                        isSelected = dest.id == activeScreen,
                                        touchSizeDp = itemTouchSizeDp,
                                        visualSizeDp = itemVisualSizeDp,
                                        iconSizeDp = iconSizeDp,
                                        activeBg = activeItemBg,
                                        activeBorder = activeItemBorder,
                                        activeTint = activeIconTint,
                                        inactiveTint = inactiveIconTint,
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onNavigate(dest.id)
                                            isExpanded = false
                                        }
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .padding(vertical = 3.dp)
                                    .width(24.dp)
                                    .height(1.dp)
                                    .background(dockBorderColor.copy(alpha = 0.7f))
                            )

                            CollapseChevronButton(
                                isAnchorRight = isAnchorRight,
                                touchSizeDp = itemTouchSizeDp,
                                tint = chevronTint,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    isExpanded = false
                                }
                            )
                        }
                    } else {
                        // --- EXPANDED HORIZONTAL ANTIGEM PILL DOCK ---
                        val hScroll = rememberScrollState()
                        Row(
                            modifier = Modifier
                                .widthIn(max = maxHorizontalPillWidth)
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (!isAnchorRight) {
                                CollapseChevronButton(
                                    isAnchorRight = false,
                                    touchSizeDp = itemTouchSizeDp,
                                    tint = chevronTint,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        isExpanded = false
                                    }
                                )
                                Box(
                                    modifier = Modifier
                                        .padding(horizontal = 3.dp)
                                        .width(1.dp)
                                        .height(22.dp)
                                        .background(dockBorderColor.copy(alpha = 0.7f))
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .horizontalScroll(hScroll),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                visibleItems.forEach { dest ->
                                    WorkspaceDockIconItem(
                                        destination = dest,
                                        isSelected = dest.id == activeScreen,
                                        touchSizeDp = itemTouchSizeDp,
                                        visualSizeDp = itemVisualSizeDp,
                                        iconSizeDp = iconSizeDp,
                                        activeBg = activeItemBg,
                                        activeBorder = activeItemBorder,
                                        activeTint = activeIconTint,
                                        inactiveTint = inactiveIconTint,
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onNavigate(dest.id)
                                            isExpanded = false
                                        }
                                    )
                                }
                            }

                            if (isAnchorRight) {
                                Box(
                                    modifier = Modifier
                                        .padding(horizontal = 3.dp)
                                        .width(1.dp)
                                        .height(22.dp)
                                        .background(dockBorderColor.copy(alpha = 0.7f))
                                )
                                CollapseChevronButton(
                                    isAnchorRight = true,
                                    touchSizeDp = itemTouchSizeDp,
                                    tint = chevronTint,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        isExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceDockIconItem(
    destination: SwitcherDestination,
    isSelected: Boolean,
    touchSizeDp: androidx.compose.ui.unit.Dp,
    visualSizeDp: androidx.compose.ui.unit.Dp,
    iconSizeDp: androidx.compose.ui.unit.Dp,
    activeBg: Color,
    activeBorder: Color,
    activeTint: Color,
    inactiveTint: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(touchSizeDp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("floating_switcher_item_${destination.id}"),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(visualSizeDp)
                .clip(CircleShape)
                .background(if (isSelected) activeBg else Color.Transparent)
                .then(
                    if (isSelected) {
                        Modifier.border(1.2.dp, activeBorder, CircleShape)
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = destination.icon,
                contentDescription = destination.label,
                tint = if (isSelected) activeTint else inactiveTint,
                modifier = Modifier.size(iconSizeDp)
            )
        }
    }
}

@Composable
private fun CollapseChevronButton(
    isAnchorRight: Boolean,
    touchSizeDp: androidx.compose.ui.unit.Dp,
    tint: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(touchSizeDp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("floating_switcher_collapse"),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (isAnchorRight) Icons.Default.ChevronRight else Icons.Default.ChevronLeft,
            contentDescription = "Collapse workspace switcher",
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
    }
}

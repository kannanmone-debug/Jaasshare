package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PhonelinkSetup
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import kotlin.math.min

private val SendBlueStart = Color(0xFF2575FC)
private val SendBlueEnd = Color(0xFF0B57D0)
private val ReceiveGreenStart = Color(0xFF22A958)
private val ReceiveGreenEnd = Color(0xFF137333)
private val AccentBlue = Color(0xFF0B57D0)
private val AccentGreen = Color(0xFF137333)
private val AccentTealBlue = Color(0xFF0284C7)

@Composable
fun HomeScreen(
    onNavigateSend: () -> Unit,
    onNavigateReceive: () -> Unit,
    onNavigateNearby: () -> Unit,
    onNavigatePhoneTransfer: () -> Unit,
    onNavigateHistory: () -> Unit,
    onNavigateSettings: () -> Unit,
    onNavigateAbout: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter
    ) {
        val isCompactHeight = maxHeight < 620.dp
        val isTallScreen = maxHeight > 820.dp

        val sectionSpacing = when {
            isCompactHeight -> 14.dp
            isTallScreen -> 22.dp
            else -> 18.dp
        }
        val heroHeight = when {
            isCompactHeight -> 116.dp
            isTallScreen -> 164.dp
            else -> 146.dp
        }
        val primaryCardHeight = when {
            isCompactHeight -> 150.dp
            isTallScreen -> 192.dp
            else -> 178.dp
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(sectionSpacing)
        ) {
            // 1. Top App Bar
            HomeTopBar(
                isDarkTheme = isDarkTheme,
                onNavigateSettings = onNavigateSettings,
                onNavigateAbout = onNavigateAbout
            )

            // 2. File Sharing Hero Section
            FileSharingHeroIllustration(
                isDarkTheme = isDarkTheme,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(heroHeight)
            )

            // 3 & 4. Primary Action Cards: SEND FILES & RECEIVE FILES
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val useSideBySide = maxWidth >= 300.dp
                if (useSideBySide) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        PrimaryActionShareCard(
                            title = stringResource(id = R.string.home_send_files),
                            icon = Icons.AutoMirrored.Rounded.Send,
                            gradientColors = listOf(SendBlueStart, SendBlueEnd),
                            shadowColor = SendBlueEnd,
                            cardHeight = primaryCardHeight,
                            onClick = onNavigateSend,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_send_files_card")
                        )
                        PrimaryActionShareCard(
                            title = stringResource(id = R.string.home_receive_files),
                            icon = Icons.Rounded.Download,
                            gradientColors = listOf(ReceiveGreenStart, ReceiveGreenEnd),
                            shadowColor = ReceiveGreenEnd,
                            cardHeight = primaryCardHeight,
                            onClick = onNavigateReceive,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_receive_files_card")
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        PrimaryActionShareCard(
                            title = stringResource(id = R.string.home_send_files),
                            icon = Icons.AutoMirrored.Rounded.Send,
                            gradientColors = listOf(SendBlueStart, SendBlueEnd),
                            shadowColor = SendBlueEnd,
                            cardHeight = primaryCardHeight,
                            onClick = onNavigateSend,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_send_files_card")
                        )
                        PrimaryActionShareCard(
                            title = stringResource(id = R.string.home_receive_files),
                            icon = Icons.Rounded.Download,
                            gradientColors = listOf(ReceiveGreenStart, ReceiveGreenEnd),
                            shadowColor = ReceiveGreenEnd,
                            cardHeight = primaryCardHeight,
                            onClick = onNavigateReceive,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_receive_files_card")
                        )
                    }
                }
            }

            // 5. Navigation Cards: Nearby Devices, Phone Transfer, Transfer History
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                HomeNavigationCard(
                    title = "Nearby Devices",
                    icon = Icons.Rounded.Radar,
                    iconTint = if (isDarkTheme) MaterialTheme.colorScheme.primary else AccentBlue,
                    iconContainerColor = if (isDarkTheme) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        Color(0xFFEAF2FF)
                    },
                    isDarkTheme = isDarkTheme,
                    onClick = onNavigateNearby,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("home_nearby_devices_card")
                )
                HomeNavigationCard(
                    title = "Phone Transfer",
                    icon = Icons.Rounded.PhonelinkSetup,
                    iconTint = if (isDarkTheme) MaterialTheme.colorScheme.secondary else AccentGreen,
                    iconContainerColor = if (isDarkTheme) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        Color(0xFFE6F6EC)
                    },
                    isDarkTheme = isDarkTheme,
                    onClick = onNavigatePhoneTransfer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("home_phone_transfer_card")
                )
                HomeNavigationCard(
                    title = "Transfer History",
                    icon = Icons.Rounded.History,
                    iconTint = if (isDarkTheme) MaterialTheme.colorScheme.primary else AccentTealBlue,
                    iconContainerColor = if (isDarkTheme) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        Color(0xFFE8F4FD)
                    },
                    isDarkTheme = isDarkTheme,
                    onClick = onNavigateHistory,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("home_transfer_history_card")
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun HomeTopBar(
    isDarkTheme: Boolean,
    onNavigateSettings: () -> Unit,
    onNavigateAbout: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_jaas_share_emblem),
                contentDescription = stringResource(id = R.string.app_name),
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
            )
            Text(
                text = stringResource(id = R.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("home_app_title")
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val actionBg = if (isDarkTheme) {
                MaterialTheme.colorScheme.surfaceVariant
            } else {
                Color(0xFFF3F6FA)
            }
            val actionTint = MaterialTheme.colorScheme.onSurfaceVariant

            IconButton(
                onClick = onNavigateSettings,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("home_settings_button")
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(actionBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = "Settings",
                        tint = actionTint,
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
            IconButton(
                onClick = onNavigateAbout,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("home_about_button")
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(actionBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = "About JAAS SHARE",
                        tint = actionTint,
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun FileSharingHeroIllustration(
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier
) {
    val blueAccent = if (isDarkTheme) Color(0xFF4C9AFF) else AccentBlue
    val greenAccent = if (isDarkTheme) Color(0xFF34D378) else AccentGreen
    val phoneSurface = if (isDarkTheme) Color(0xFF121A28) else Color.White
    val centerBadgeFill = if (isDarkTheme) Color(0xFF172133) else Color.White

    val infiniteTransition = rememberInfiniteTransition(label = "hero_transfer_flow")
    val dashPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 36f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "transfer_dash_phase"
    )

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h / 2f

            val phoneH = min(h * 0.78f, w * 0.25f)
            val phoneW = phoneH * 0.56f
            val centerSpacing = min(w * 0.30f, phoneH * 1.12f)

            val leftPhoneCx = cx - centerSpacing
            val rightPhoneCx = cx + centerSpacing
            val phoneTop = cy - phoneH / 2f
            val phoneCorner = CornerRadius(12.dp.toPx(), 12.dp.toPx())
            val strokePx = 2.dp.toPx()

            // Minimal soft backdrop auras behind the two smartphones
            drawCircle(
                color = blueAccent.copy(alpha = if (isDarkTheme) 0.14f else 0.08f),
                radius = phoneH * 0.58f,
                center = Offset(leftPhoneCx, cy)
            )
            drawCircle(
                color = greenAccent.copy(alpha = if (isDarkTheme) 0.14f else 0.08f),
                radius = phoneH * 0.58f,
                center = Offset(rightPhoneCx, cy)
            )

            // Left smartphone (Blue - Sender)
            val leftPhoneX = leftPhoneCx - phoneW / 2f
            drawRoundRect(
                color = blueAccent.copy(alpha = 0.12f),
                topLeft = Offset(leftPhoneX, phoneTop + 3.dp.toPx()),
                size = Size(phoneW, phoneH),
                cornerRadius = phoneCorner
            )
            drawRoundRect(
                color = phoneSurface,
                topLeft = Offset(leftPhoneX, phoneTop),
                size = Size(phoneW, phoneH),
                cornerRadius = phoneCorner
            )
            drawRoundRect(
                color = blueAccent.copy(alpha = 0.85f),
                topLeft = Offset(leftPhoneX, phoneTop),
                size = Size(phoneW, phoneH),
                cornerRadius = phoneCorner,
                style = Stroke(width = strokePx)
            )
            // Inner screen
            val screenInsetX = phoneW * 0.11f
            val screenInsetTop = phoneH * 0.13f
            val screenInsetBottom = phoneH * 0.10f
            drawRoundRect(
                color = blueAccent.copy(alpha = 0.08f),
                topLeft = Offset(leftPhoneX + screenInsetX, phoneTop + screenInsetTop),
                size = Size(
                    phoneW - screenInsetX * 2f,
                    phoneH - screenInsetTop - screenInsetBottom
                ),
                cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx())
            )
            // Top speaker pill
            val speakerW = phoneW * 0.30f
            val speakerH = 2.2.dp.toPx()
            drawRoundRect(
                color = blueAccent.copy(alpha = 0.38f),
                topLeft = Offset(leftPhoneCx - speakerW / 2f, phoneTop + phoneH * 0.055f),
                size = Size(speakerW, speakerH),
                cornerRadius = CornerRadius(speakerH / 2f, speakerH / 2f)
            )
            // File card inside Left phone
            val fileW = phoneW * 0.42f
            val fileH = fileW * 1.18f
            val leftFileX = leftPhoneCx - fileW / 2f
            val leftFileY = cy - fileH / 2f + 2.dp.toPx()
            drawRoundRect(
                color = blueAccent,
                topLeft = Offset(leftFileX, leftFileY),
                size = Size(fileW, fileH),
                cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
            )
            // Minimal lines on left file card
            val lineStartX = leftFileX + fileW * 0.24f
            val lineEndX = leftFileX + fileW * 0.76f
            drawLine(
                color = Color.White,
                start = Offset(lineStartX, leftFileY + fileH * 0.38f),
                end = Offset(lineEndX, leftFileY + fileH * 0.38f),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawLine(
                color = Color.White.copy(alpha = 0.8f),
                start = Offset(lineStartX, leftFileY + fileH * 0.60f),
                end = Offset(leftFileX + fileW * 0.62f, leftFileY + fileH * 0.60f),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round
            )

            // Right smartphone (Green - Receiver)
            val rightPhoneX = rightPhoneCx - phoneW / 2f
            drawRoundRect(
                color = greenAccent.copy(alpha = 0.12f),
                topLeft = Offset(rightPhoneX, phoneTop + 3.dp.toPx()),
                size = Size(phoneW, phoneH),
                cornerRadius = phoneCorner
            )
            drawRoundRect(
                color = phoneSurface,
                topLeft = Offset(rightPhoneX, phoneTop),
                size = Size(phoneW, phoneH),
                cornerRadius = phoneCorner
            )
            drawRoundRect(
                color = greenAccent.copy(alpha = 0.85f),
                topLeft = Offset(rightPhoneX, phoneTop),
                size = Size(phoneW, phoneH),
                cornerRadius = phoneCorner,
                style = Stroke(width = strokePx)
            )
            // Inner screen
            drawRoundRect(
                color = greenAccent.copy(alpha = 0.08f),
                topLeft = Offset(rightPhoneX + screenInsetX, phoneTop + screenInsetTop),
                size = Size(
                    phoneW - screenInsetX * 2f,
                    phoneH - screenInsetTop - screenInsetBottom
                ),
                cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx())
            )
            // Top speaker pill
            drawRoundRect(
                color = greenAccent.copy(alpha = 0.38f),
                topLeft = Offset(rightPhoneCx - speakerW / 2f, phoneTop + phoneH * 0.055f),
                size = Size(speakerW, speakerH),
                cornerRadius = CornerRadius(speakerH / 2f, speakerH / 2f)
            )
            // File card inside Right phone
            val rightFileX = rightPhoneCx - fileW / 2f
            val rightFileY = cy - fileH / 2f + 2.dp.toPx()
            drawRoundRect(
                color = greenAccent,
                topLeft = Offset(rightFileX, rightFileY),
                size = Size(fileW, fileH),
                cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
            )
            // Minimal checkmark inside right file card
            val checkPath = Path().apply {
                moveTo(rightFileX + fileW * 0.28f, rightFileY + fileH * 0.52f)
                lineTo(rightFileX + fileW * 0.45f, rightFileY + fileH * 0.68f)
                lineTo(rightFileX + fileW * 0.74f, rightFileY + fileH * 0.36f)
            }
            drawPath(
                path = checkPath,
                color = Color.White,
                style = Stroke(
                    width = 2.2.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )

            // Transfer curves between the two smartphones
            val arcStartX = leftPhoneCx + phoneW * 0.5f + 10.dp.toPx()
            val arcEndX = rightPhoneCx - phoneW * 0.5f - 10.dp.toPx()
            if (arcEndX > arcStartX + 12.dp.toPx()) {
                val topArcY = cy - phoneH * 0.16f
                val bottomArcY = cy + phoneH * 0.16f
                val arcBow = phoneH * 0.28f

                val topArc = Path().apply {
                    moveTo(arcStartX, topArcY)
                    quadraticTo(cx, topArcY - arcBow, arcEndX, topArcY)
                }
                drawPath(
                    path = topArc,
                    color = blueAccent.copy(alpha = 0.85f),
                    style = Stroke(
                        width = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                        pathEffect = PathEffect.dashPathEffect(
                            intervals = floatArrayOf(8.dp.toPx(), 6.dp.toPx()),
                            phase = -dashPhase
                        )
                    )
                )
                // Arrowhead on right end of top blue arc
                val arrowLen = 5.5.dp.toPx()
                val topArrow = Path().apply {
                    moveTo(arcEndX - arrowLen, topArcY - arrowLen * 0.75f)
                    lineTo(arcEndX, topArcY)
                    lineTo(arcEndX - arrowLen * 0.9f, topArcY + arrowLen * 0.5f)
                }
                drawPath(
                    path = topArrow,
                    color = blueAccent,
                    style = Stroke(
                        width = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )

                val bottomArc = Path().apply {
                    moveTo(arcEndX, bottomArcY)
                    quadraticTo(cx, bottomArcY + arcBow, arcStartX, bottomArcY)
                }
                drawPath(
                    path = bottomArc,
                    color = greenAccent.copy(alpha = 0.85f),
                    style = Stroke(
                        width = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                        pathEffect = PathEffect.dashPathEffect(
                            intervals = floatArrayOf(8.dp.toPx(), 6.dp.toPx()),
                            phase = -dashPhase
                        )
                    )
                )
                // Arrowhead on left end of bottom green arc
                val bottomArrow = Path().apply {
                    moveTo(arcStartX + arrowLen, bottomArcY + arrowLen * 0.75f)
                    lineTo(arcStartX, bottomArcY)
                    lineTo(arcStartX + arrowLen * 0.9f, bottomArcY - arrowLen * 0.5f)
                }
                drawPath(
                    path = bottomArrow,
                    color = greenAccent,
                    style = Stroke(
                        width = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )

                // Minimal central exchange pill
                val pillRadius = 15.dp.toPx()
                drawCircle(
                    color = blueAccent.copy(alpha = 0.12f),
                    radius = pillRadius + 1.5.dp.toPx(),
                    center = Offset(cx, cy + 1.5.dp.toPx())
                )
                drawCircle(
                    color = centerBadgeFill,
                    radius = pillRadius,
                    center = Offset(cx, cy)
                )
                drawCircle(
                    brush = Brush.linearGradient(listOf(blueAccent, greenAccent)),
                    radius = pillRadius,
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.6.dp.toPx())
                )

                // Opposing minimal exchange arrows inside center pill
                val arrHalfW = 5.5.dp.toPx()
                val arrYOffset = 3.2.dp.toPx()
                val tip = 2.8.dp.toPx()
                // Upper right arrow (blue)
                drawLine(
                    color = blueAccent,
                    start = Offset(cx - arrHalfW, cy - arrYOffset),
                    end = Offset(cx + arrHalfW, cy - arrYOffset),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawPath(
                    path = Path().apply {
                        moveTo(cx + arrHalfW - tip, cy - arrYOffset - tip)
                        lineTo(cx + arrHalfW, cy - arrYOffset)
                        lineTo(cx + arrHalfW - tip, cy - arrYOffset + tip)
                    },
                    color = blueAccent,
                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                // Lower left arrow (green)
                drawLine(
                    color = greenAccent,
                    start = Offset(cx + arrHalfW, cy + arrYOffset),
                    end = Offset(cx - arrHalfW, cy + arrYOffset),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawPath(
                    path = Path().apply {
                        moveTo(cx - arrHalfW + tip, cy + arrYOffset - tip)
                        lineTo(cx - arrHalfW, cy + arrYOffset)
                        lineTo(cx - arrHalfW + tip, cy + arrYOffset + tip)
                    },
                    color = greenAccent,
                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        }
    }
}

@Composable
private fun PrimaryActionShareCard(
    title: String,
    icon: ImageVector,
    gradientColors: List<Color>,
    shadowColor: Color,
    cardHeight: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    var isFocused by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.96f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "primary_card_press_scale"
    )
    val elevation by animateDpAsState(
        targetValue = if (isPressed) 3.dp else 10.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "primary_card_elevation"
    )

    val cardShape = RoundedCornerShape(26.dp)

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = elevation,
                shape = cardShape,
                ambientColor = shadowColor.copy(alpha = 0.35f),
                spotColor = shadowColor.copy(alpha = 0.40f)
            )
            .clip(cardShape)
            .background(brush = Brush.linearGradient(colors = gradientColors))
            .then(
                if (isFocused) {
                    Modifier.border(
                        width = 2.5.dp,
                        color = Color.White.copy(alpha = 0.92f),
                        shape = cardShape
                    )
                } else {
                    Modifier
                }
            )
            .onFocusChanged { isFocused = it.isFocused }
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = Color.White),
                onClick = onClick
            )
            .focusable()
            .height(cardHeight)
            .padding(horizontal = 16.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(66.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.20f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = Color.White,
                    modifier = Modifier.size(34.dp)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 16.sp,
                    letterSpacing = 0.6.sp
                ),
                fontWeight = FontWeight.Bold,
                color = Color.White,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun HomeNavigationCard(
    title: String,
    icon: ImageVector,
    iconTint: Color,
    iconContainerColor: Color,
    isDarkTheme: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    var isFocused by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.985f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "nav_card_press_scale"
    )
    val borderWidth by animateDpAsState(
        targetValue = if (isFocused) 2.dp else 1.dp,
        animationSpec = spring(),
        label = "nav_card_border_width"
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            isFocused -> iconTint
            isDarkTheme -> MaterialTheme.colorScheme.outline
            else -> Color(0xFFE7EDF4)
        },
        label = "nav_card_border_color"
    )

    val cardShape = RoundedCornerShape(20.dp)
    val containerColor = if (isDarkTheme) {
        MaterialTheme.colorScheme.surfaceVariant
    } else {
        Color.White
    }

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = cardShape,
        color = containerColor,
        shadowElevation = if (isDarkTheme) 0.dp else 3.dp,
        border = BorderStroke(borderWidth, borderColor),
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { isFocused = it.isFocused }
            .heightIn(min = 68.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(iconContainerColor),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

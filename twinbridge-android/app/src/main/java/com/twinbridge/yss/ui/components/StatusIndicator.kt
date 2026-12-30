package com.twinbridge.yss.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.unit.dp
import com.twinbridge.yss.ui.theme.SuccessGreen
import com.twinbridge.yss.ui.theme.WarningOrange

@Composable
fun StatusIndicator(
    isConnected: Boolean,
    label: String,
    modifier: Modifier = Modifier
) {
    // 颜色平滑过渡
    val color by animateColorAsState(
        targetValue = if (isConnected) SuccessGreen else WarningOrange,
        animationSpec = tween(800, easing = EaseOutCubic)
    )

    // 呼吸脉冲动画 (连接时)
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.9f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse
        )
    )
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.5f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse
        )
    )

    val dotScale = if (isConnected) pulseScale else 1f
    val dotAlpha = if (isConnected) pulseAlpha else 0.6f

    // 标签淡入
    val labelAlpha by animateFloatAsState(
        targetValue = 1f,
        animationSpec = tween(400)
    )

    Row(
        modifier = modifier.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 外圈光晕
        if (isConnected) {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .scale(pulseScale * 1.3f)
                    .alpha(pulseAlpha * 0.3f)
                    .clip(CircleShape)
                    .background(color)
            )
        }
        Box(
            modifier = Modifier
                .scale(dotScale)
                .alpha(dotAlpha)
                .size(10.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = labelAlpha)
        )
    }
}

package com.twinbridge.yss.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.twinbridge.yss.ui.theme.SpringBouncy
import com.twinbridge.yss.ui.theme.SpringSnappy

data class NavItem(
    val label: String,
    val icon: ImageVector,
    val route: String
)

@Composable
fun AnimatedBottomBar(
    items: List<NavItem>,
    selectedIndex: Int,
    onItemSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    NavigationBar(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp
    ) {
        items.forEachIndexed { index, item ->
            val selected = selectedIndex == index

            // 图标缩放: 选中时弹跳放大
            val iconScale by animateFloatAsState(
                targetValue = if (selected) 1.18f else 1f,
                animationSpec = SpringBouncy
            )

            // 图标垂直位移: 选中时微微上浮
            val iconOffsetY by animateFloatAsState(
                targetValue = if (selected) -2f else 0f,
                animationSpec = SpringSnappy
            )

            // 背景指示器动画
            val bgAlpha by animateFloatAsState(
                targetValue = if (selected) 1f else 0f,
                animationSpec = tween(280)
            )

            NavigationBarItem(
                icon = {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .offset(y = iconOffsetY.dp)
                            .scale(iconScale)
                    ) {
                        // 选中时背景光晕
                        if (selected) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .offset(y = 4.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.radialGradient(
                                            colors = listOf(
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.15f * bgAlpha),
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0f)
                                            )
                                        )
                                    )
                            )
                        }
                        Icon(
                            imageVector = item.icon,
                            contentDescription = item.label
                        )
                    }
                },
                label = {
                    AnimatedContent(targetState = selected) { sel ->
                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier
                                .scale(if (sel) 1.05f else 1f)
                                .offset(y = if (sel) 1.dp else 0.dp)
                        )
                    }
                },
                selected = selected,
                onClick = { onItemSelected(index) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                )
            )
        }
    }
}

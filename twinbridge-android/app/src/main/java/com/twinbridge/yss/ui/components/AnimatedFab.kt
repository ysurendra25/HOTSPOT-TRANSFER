package com.twinbridge.yss.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.twinbridge.yss.ui.theme.SpringBouncy

@Composable
fun AnimatedFab(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    extended: Boolean = true,
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primaryContainer
) {
    var pressed by remember { mutableStateOf(false) }

    val fabScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = SpringBouncy
    )

    ExtendedFloatingActionButton(
        onClick = {
            pressed = true
            onClick()
        },
        modifier = modifier.scale(fabScale),
        icon = {
            AnimatedContent(targetState = extended) { ext ->
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.scale(if (ext) 1f else 1.1f)
                )
            }
        },
        text = {
            AnimatedVisibility(
                visible = extended,
                enter = fadeIn(tween(250)) + expandHorizontally(
                    spring(dampingRatio = 0.5f),
                    expandFrom = Alignment.Start
                ),
                exit = fadeOut(tween(150)) + shrinkHorizontally(
                    spring(dampingRatio = 0.6f),
                    shrinkTowards = Alignment.Start
                )
            ) {
                Text(label)
            }
        },
        containerColor = containerColor,
        shape = RoundedCornerShape(16.dp)
    )
}

package com.twinbridge.yss.ui.theme

import androidx.compose.animation.core.*
import androidx.compose.animation.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

/**
 * 统一动画规格 —— 所有动画参数集中管理，确保全局一致的动画体验。
 */

// ── Spring 弹簧规格 ──
val SpringBouncy = spring<Float>(
    dampingRatio = Spring.DampingRatioMediumBouncy,
    stiffness = 300f
)
val SpringSnappy = spring<Float>(
    dampingRatio = Spring.DampingRatioLowBouncy,
    stiffness = 500f
)
val SpringSmooth = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 250f
)
val SpringStiff = spring<Float>(
    dampingRatio = Spring.DampingRatioMediumBouncy,
    stiffness = 800f
)

// ── Tween 缓动规格 ──
val TweenEaseOut = tween<Float>(durationMillis = 350, easing = EaseOutCubic)
val TweenEaseInOut = tween<Float>(durationMillis = 300, easing = EaseInOutCubic)
val TweenQuick = tween<Float>(durationMillis = 200, easing = EaseOutQuad)

// ── 淡入 + 位移 EnterTransition ──
fun fadeInUp(delay: Int = 0): EnterTransition =
    fadeIn(animationSpec = TweenEaseOut, initialAlpha = 0f) +
    slideInVertically(
        animationSpec = tween(400, delayMillis = delay, easing = EaseOutCubic),
        initialOffsetY = { it / 8 }
    )

fun fadeInDown(delay: Int = 0): EnterTransition =
    fadeIn(animationSpec = TweenEaseOut) +
    slideInVertically(
        animationSpec = tween(400, delayMillis = delay, easing = EaseOutCubic),
        initialOffsetY = { -it / 8 }
    )

fun scaleIn(delay: Int = 0): EnterTransition =
    fadeIn(animationSpec = tween(250, delayMillis = delay)) +
    scaleIn(
        animationSpec = tween(350, delayMillis = delay, easing = EaseOutBack),
        initialScale = 0.85f
    )

fun fadeOutDown(): ExitTransition =
    fadeOut(animationSpec = tween(200, easing = EaseInCubic)) +
    slideOutVertically(
        animationSpec = tween(200, easing = EaseInCubic),
        targetOffsetY = { it / 6 }
    )

// ── 列表交错动画延迟计算 ──
fun staggerDelay(index: Int, baseDelay: Int = 40): Int = index * baseDelay

// ── 常用数值动画 ──
@Composable
fun animatePressScale(isPressed: Boolean): Float {
    val anim = animateFloatAsState(
        targetValue = if (isPressed) 0.95f else 1f,
        animationSpec = SpringStiff
    )
    return anim.value
}

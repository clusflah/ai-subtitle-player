package com.aisub.player.ui

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/** 运行在电视上（Android TV / Google TV）：用遥控器操作，按 10 英尺观看距离排版。 */
val LocalTv = staticCompositionLocalOf { false }

/** 大屏横向布局：电视，或横屏的平板（最短边 ≥ 600dp）。手机始终是 false，布局不变。 */
val LocalWideLayout = staticCompositionLocalOf { false }

fun isTvDevice(context: Context): Boolean =
    context.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        // 调试版在手机上模拟电视：adb shell run-as <包名> touch files/force_tv
        (com.aisub.player.BuildConfig.DEBUG && java.io.File(context.filesDir, "force_tv").exists())

/**
 * 手机端退出全屏或离开/恢复播放器时强制切回竖屏，避免从画中画、小窗或横屏退出后再次进入仍停在横屏。
 * 电视端始终保持系统横向布局，不做竖屏覆盖。
 */
fun android.app.Activity.restorePortraitIfPhone() {
    if (isTvDevice(this)) return
    if (requestedOrientation != android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) {
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
}

/**
 * 提供 LocalTv / LocalWideLayout。电视上字号整体放大一点，
 * 获得焦点的按钮、列表项用品牌橙色的明显底色（手机上焦点基本用不到，保持原样）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProvideScreenClass(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val tv = remember { isTvDevice(context) }
    val config = LocalConfiguration.current
    val wide = tv || (config.orientation == Configuration.ORIENTATION_LANDSCAPE && config.smallestScreenWidthDp >= 600)
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalTv provides tv,
        LocalWideLayout provides wide,
        LocalDensity provides if (tv) Density(density.density, density.fontScale * 1.1f) else density,
        content = content,
    )
}

/** 电视上让所有带水波纹的控件（按钮、菜单项、Surface 卡片）获得焦点时有明显的橙色底色。在 MaterialTheme 里面调用。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TvRipple(content: @Composable () -> Unit) {
    if (!LocalTv.current) return content()
    CompositionLocalProvider(
        LocalRippleConfiguration provides RippleConfiguration(
            color = MaterialTheme.colorScheme.primary,
            rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.42f, hoveredAlpha = 0.08f, pressedAlpha = 0.28f),
        ),
        content = content,
    )
}

/**
 * 电视上获得焦点时画一圈橙色描边（可选轻微放大、可选填充明显底色），放在 clickable / Surface 的 modifier 前面。
 * 采用无 Snapshot 状态、零重组的 [ModifierNodeElement]：
 * 避免 LazyColumn / LazyRow / LazyVerticalGrid 在方向键滚动回收槽位时触发 deactivated 节点状态写入、
 * 避免频繁创建销毁 RenderNode，也不改变 LayoutCoordinates 焦点包围盒，彻底防止电视端高速滚动崩溃。
 * 手机上直接原样返回，零开销。
 */
@Composable
fun Modifier.tvFocusRing(
    shape: Shape = RoundedCornerShape(12.dp),
    color: Color = Color.Unspecified,
    scale: Boolean = false,
    fillBackground: Boolean = false,
): Modifier {
    if (!LocalTv.current) return this
    val primary = MaterialTheme.colorScheme.primary
    val strokeColor = if (color.isSpecified) color else primary
    val fillColor = if (fillBackground) primary.copy(alpha = 0.65f) else Color.Unspecified
    return this.then(
        TvFocusRingElement(
            shape = shape,
            strokeColor = strokeColor,
            fillColor = fillColor,
            scale = scale,
        ),
    )
}

private data class TvFocusRingElement(
    val shape: Shape,
    val strokeColor: Color,
    val fillColor: Color,
    val scale: Boolean,
) : ModifierNodeElement<TvFocusRingNode>() {
    override fun create(): TvFocusRingNode = TvFocusRingNode(shape, strokeColor, fillColor, scale)

    override fun update(node: TvFocusRingNode) {
        node.shape = shape
        node.strokeColor = strokeColor
        node.fillColor = fillColor
        node.scale = scale
        if (node.isAttached) node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "tvFocusRing"
        properties["shape"] = shape
        properties["strokeColor"] = strokeColor
        properties["fillColor"] = fillColor
        properties["scale"] = scale
    }
}

private class TvFocusRingNode(
    var shape: Shape,
    var strokeColor: Color,
    var fillColor: Color,
    var scale: Boolean,
) : Modifier.Node(), FocusEventModifierNode, DrawModifierNode {
    private var focused: Boolean = false

    override fun onFocusEvent(focusState: FocusState) {
        val next = focusState.isFocused
        if (focused != next) {
            focused = next
            if (isAttached) invalidateDraw()
        }
    }

    override fun onReset() {
        focused = false
    }

    override fun onDetach() {
        focused = false
    }

    override fun ContentDrawScope.draw() {
        if (!focused || size.width <= 0f || size.height <= 0f) {
            drawContent()
            return
        }
        val render: ContentDrawScope.() -> Unit = {
            if (fillColor.isSpecified) {
                val fillOutline = shape.createOutline(size, layoutDirection, this)
                drawOutline(outline = fillOutline, color = fillColor)
            }
            drawContent()
            val strokePx = 3.dp.toPx()
            val half = strokePx / 2f
            if (size.width > strokePx && size.height > strokePx) {
                inset(half, half, half, half) {
                    val strokeOutline = shape.createOutline(this.size, layoutDirection, this)
                    drawOutline(outline = strokeOutline, color = strokeColor, style = Stroke(width = strokePx))
                }
            } else {
                val strokeOutline = shape.createOutline(size, layoutDirection, this)
                drawOutline(outline = strokeOutline, color = strokeColor, style = Stroke(width = strokePx))
            }
        }
        if (scale) {
            scale(scaleX = 1.035f, scaleY = 1.035f, pivot = center) {
                this@draw.render()
            }
        } else {
            render()
        }
    }
}

/**
 * 为支持长按选中或折叠/次级菜单的组件增加：
 * 1) 鼠标右键单击（PC / 电视外接鼠标）
 * 2) 遥控器菜单键（KEYCODE_MENU）或确认键长按
 * 3) 在单列纵向列表行或可折叠分组标题（[allowDpadRight] = true）上获得焦点时按遥控器右键（KEYCODE_DPAD_RIGHT）
 */
fun Modifier.tvSecondaryClick(
    allowDpadRight: Boolean = false,
    onSecondaryClick: (() -> Unit)?,
): Modifier {
    if (onSecondaryClick == null) return this
    return this
        .pointerInput(onSecondaryClick) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                        event.changes.forEach { it.consume() }
                        onSecondaryClick()
                    }
                }
            }
        }
        .onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val code = e.nativeKeyEvent.keyCode
            val isLongCenter = e.nativeKeyEvent.repeatCount == 1 &&
                (code == android.view.KeyEvent.KEYCODE_DPAD_CENTER || code == android.view.KeyEvent.KEYCODE_ENTER)
            if (code == android.view.KeyEvent.KEYCODE_MENU ||
                isLongCenter ||
                (allowDpadRight && code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
            ) {
                onSecondaryClick()
                true
            } else {
                false
            }
        }
}

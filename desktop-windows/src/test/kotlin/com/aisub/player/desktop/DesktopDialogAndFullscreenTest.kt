package com.aisub.player.desktop

import android.app.AlertDialog
import androidx.compose.ui.window.WindowPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Rectangle
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.ScrollPaneConstants

class DesktopDialogAndFullscreenTest {

    @Test
    fun longReleaseNotesDialogIsWrappedScrollableAndBounded() {
        val longLine = "• 代理底层支持 HTTPS 隧道：支持本地原生 TLS 隧道（HttpProxyBridge）与公网 HTTPS 代理服务器（按 Nginx / Envoy 规范 TLS ALPN / DNS 握手），全链路覆盖 OkHttp、HttpURLConnection、内嵌 WebView 与 Telegram TDLib。"
        val massiveNotes = (47 downTo 38).joinToString("\n\n") { v ->
            "【2.10.$v】\n" + List(5) { longLine }.joinToString("\n")
        }
        val workArea = Rectangle(0, 0, 1920, 1032)

        val comp = AlertDialog.buildDesktopMessageComponent(massiveNotes, workArea)

        assertTrue("Long changelog must be wrapped inside a JScrollPane", comp is JScrollPane)
        val scroll = comp as JScrollPane
        assertEquals(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER, scroll.horizontalScrollBarPolicy)
        assertEquals(ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, scroll.verticalScrollBarPolicy)
        assertTrue("Dialog content width must be bounded: ${scroll.preferredSize.width}", scroll.preferredSize.width <= 500)
        assertTrue("Dialog content height must be bounded: ${scroll.preferredSize.height}", scroll.preferredSize.height <= 280)

        val area = scroll.viewport.view as JTextArea
        assertTrue(area.lineWrap)
        assertTrue(area.wrapStyleWord)
        assertFalse(area.isEditable)
        assertEquals(0, area.caretPosition)
    }

    @Test
    fun smallScreenWorkAreaClampsDialogDimensionsProportionally() {
        val massiveNotes = List(60) { "这是一段非常长的更新说明文字用于验证小屏幕下更新弹窗不会超出屏幕边界导致底部按钮不可见。" }.joinToString("\n")
        val smallWorkArea = Rectangle(0, 0, 800, 500)

        val comp = AlertDialog.buildDesktopMessageComponent(massiveNotes, smallWorkArea)

        assertTrue(comp is JScrollPane)
        assertTrue("Width must fit small screen: ${comp.preferredSize.width}", comp.preferredSize.width <= 460)
        assertTrue("Height must fit small screen: ${comp.preferredSize.height}", comp.preferredSize.height <= 210)
    }

    @Test
    fun shortMessageUsesCompactNonScrollingTextArea() {
        val comp = AlertDialog.buildDesktopMessageComponent("已是最新版本（2.10.47）", Rectangle(0, 0, 1920, 1032))

        assertTrue("Short alert should stay compact without scrollbars", comp is JTextArea)
        assertTrue(comp.preferredSize.width in 280..480)
        assertTrue(comp.preferredSize.height < 120)
    }

    @Test
    fun fullscreenTransitionPreservesFloatingAndMaximizedPlacements() {
        // Floating -> Fullscreen -> Floating
        val (p1, s1) = DesktopWindowController.computePlacementTransition(
            current = WindowPlacement.Floating,
            savedBeforeFullscreen = WindowPlacement.Floating,
            enterFullscreen = true,
        )
        assertEquals(WindowPlacement.Fullscreen, p1)
        assertEquals(WindowPlacement.Floating, s1)

        val (p2, s2) = DesktopWindowController.computePlacementTransition(
            current = p1,
            savedBeforeFullscreen = s1,
            enterFullscreen = false,
        )
        assertEquals(WindowPlacement.Floating, p2)
        assertEquals(WindowPlacement.Floating, s2)

        // Maximized -> Fullscreen -> repeated Fullscreen -> Maximized
        val (p3, s3) = DesktopWindowController.computePlacementTransition(
            current = WindowPlacement.Maximized,
            savedBeforeFullscreen = WindowPlacement.Floating,
            enterFullscreen = true,
        )
        assertEquals(WindowPlacement.Fullscreen, p3)
        assertEquals(WindowPlacement.Maximized, s3)

        val (p4, s4) = DesktopWindowController.computePlacementTransition(
            current = p3,
            savedBeforeFullscreen = s3,
            enterFullscreen = true,
        )
        assertEquals(WindowPlacement.Fullscreen, p4)
        assertEquals(WindowPlacement.Maximized, s4)

        val (p5, _) = DesktopWindowController.computePlacementTransition(
            current = p4,
            savedBeforeFullscreen = s4,
            enterFullscreen = false,
        )
        assertEquals(WindowPlacement.Maximized, p5)

        // Fallback when saved state was somehow Fullscreen
        val (p6, _) = DesktopWindowController.computePlacementTransition(
            current = WindowPlacement.Fullscreen,
            savedBeforeFullscreen = WindowPlacement.Fullscreen,
            enterFullscreen = false,
        )
        assertEquals(WindowPlacement.Floating, p6)
    }
}

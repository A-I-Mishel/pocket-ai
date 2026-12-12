package com.pocketai.pocket.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenGraphTest {

    @Test
    fun mapsAndroidClassesToCompactRoles() {
        assertEquals("Button", ScreenGraphFormatter.roleForClass("android.widget.Button"))
        assertEquals("Radio", ScreenGraphFormatter.roleForClass("android.widget.RadioButton"))
        assertEquals("Checkbox", ScreenGraphFormatter.roleForClass("android.widget.CheckBox"))
        assertEquals("TextField", ScreenGraphFormatter.roleForClass("android.widget.EditText"))
        assertEquals("Image", ScreenGraphFormatter.roleForClass("android.widget.ImageView"))
        assertEquals("List", ScreenGraphFormatter.roleForClass("androidx.recyclerview.widget.RecyclerView"))
        assertEquals("Text", ScreenGraphFormatter.roleForClass("android.widget.TextView"))
        assertEquals("Node", ScreenGraphFormatter.roleForClass(null))
    }

    @Test
    fun formatsHeaderFlagsViewIdAndCentre() {
        val output = ScreenGraphFormatter.format(
            packageName = "com.example.app",
            nodes = listOf(
                ScreenNodeDescriptor(
                    id = "n1",
                    role = "Button",
                    label = "Send",
                    viewId = "com.example.app:id/send_btn",
                    centerX = 540,
                    centerY = 1200,
                    clickable = true,
                    enabled = true,
                ),
                ScreenNodeDescriptor(
                    id = "n2",
                    role = "TextField",
                    label = "Message",
                    centerX = 540,
                    centerY = 1400,
                    editable = true,
                    focused = true,
                ),
            ),
        )
        assertTrue(output.contains("[SCREEN_GRAPH package=com.example.app nodes=2]"))
        assertTrue(output.contains("[n1] Button \"Send\" viewId=com.example.app:id/send_btn center=540,1200 [clickable]"))
        assertTrue(output.contains("[n2] TextField \"Message\" center=540,1400 [editable,focused]"))
        assertTrue(output.contains("[END SCREEN_GRAPH]"))
    }

    @Test
    fun redactsPasswordLabelsAndEscapesQuotes() {
        val output = ScreenGraphFormatter.format(
            packageName = "com.example.app",
            nodes = listOf(
                ScreenNodeDescriptor(
                    id = "n1",
                    role = "TextField",
                    label = "hunter2-secret",
                    password = true,
                ),
                ScreenNodeDescriptor(
                    id = "n2",
                    role = "Text",
                    label = "Say \"hi\"\nnow",
                ),
            ),
        )
        assertFalse(output.contains("hunter2-secret"))
        assertTrue(output.contains("[REDACTED]"))
        assertTrue(output.contains("password"))
        assertFalse(output.contains("Say \"hi\""))
        assertTrue(output.contains("Say 'hi' now"))
    }

    @Test
    fun truncatesLongLabelsAndCapsNodes() {
        val longLabel = "x".repeat(500)
        val nodes = (1..150).map { index ->
            ScreenNodeDescriptor(
                id = "n$index",
                role = "Text",
                label = if (index == 1) longLabel else "item $index",
            )
        }
        val output = ScreenGraphFormatter.format("com.example.app", nodes)
        assertTrue(output.contains("nodes=${ScreenGraphFormatter.MAX_NODES}"))
        assertFalse(output.contains("[n150]"))
        assertTrue(output.lines().none { it.length > 220 })
    }

    @Test
    fun emptyGraphUsesExistingEmptyMessage() {
        assertEquals(
            "Screen is empty or not accessible.",
            ScreenGraphFormatter.format("com.example.app", emptyList()),
        )
    }
}

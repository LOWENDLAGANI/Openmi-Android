package com.minetallest.openmi

import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.ChatSegment
import com.minetallest.openmi.data.ToolExecutionItem
import com.minetallest.openmi.remote.RemoteChatMessage
import com.minetallest.openmi.remote.RemoteMessagePart
import com.minetallest.openmi.ui.ActivityStep
import com.minetallest.openmi.ui.AssistantTimelineBlock
import com.minetallest.openmi.ui.buildGroupHeadline
import com.minetallest.openmi.ui.buildGroupSubtitle
import com.minetallest.openmi.ui.buildLocalTimelineBlocks
import com.minetallest.openmi.ui.buildRemoteTimelineBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityGroupTest {

    @Test
    fun `local timeline groups consecutive thinking and tools and starts a new group after text`() {
        val t1 = ToolExecutionItem(callId = "c1", toolName = "run_command", summary = "ls", inputPreview = "ls -la", isRunning = false, exitCode = 0)
        val t2 = ToolExecutionItem(callId = "c2", toolName = "read_file", summary = "Read Main.kt", inputPreview = "Main.kt", isRunning = false, exitCode = 0)
        val t3 = ToolExecutionItem(callId = "c3", toolName = "run_command", summary = "test", inputPreview = "./gradlew test", isRunning = true)

        val msg = ChatMessage(
            id = "m1",
            role = "assistant",
            isStreaming = true,
            tools = listOf(t1, t2, t3),
            segments = listOf(
                ChatSegment(id = "t_0", kind = ChatMessage.SEGMENT_THINKING, text = "Inspecting workspace"),
                ChatSegment(id = "tool_c1", kind = ChatMessage.SEGMENT_TOOL, toolCallId = "c1"),
                ChatSegment(id = "t_2", kind = ChatMessage.SEGMENT_THINKING, text = "Reading Main.kt next"),
                ChatSegment(id = "tool_c2", kind = ChatMessage.SEGMENT_TOOL, toolCallId = "c2"),
                ChatSegment(id = "x_4", kind = ChatMessage.SEGMENT_TEXT, text = "I found the file, now running tests."),
                ChatSegment(id = "t_5", kind = ChatMessage.SEGMENT_THINKING, text = "Running test suite"),
                ChatSegment(id = "tool_c3", kind = ChatMessage.SEGMENT_TOOL, toolCallId = "c3"),
            ),
        )

        val blocks = buildLocalTimelineBlocks(msg, hideThinking = false)
        assertEquals(3, blocks.size)

        val firstGroup = blocks[0] as AssistantTimelineBlock.ActivityGroup
        assertEquals(4, firstGroup.steps.size)
        assertTrue(firstGroup.steps[0] is ActivityStep.Thinking)
        assertTrue(firstGroup.steps[1] is ActivityStep.Tool)
        assertTrue(firstGroup.steps[2] is ActivityStep.Thinking)
        assertTrue(firstGroup.steps[3] is ActivityStep.Tool)

        val textBlock = blocks[1] as AssistantTimelineBlock.Text
        assertEquals("I found the file, now running tests.", textBlock.text)

        val secondGroup = blocks[2] as AssistantTimelineBlock.ActivityGroup
        assertEquals(2, secondGroup.steps.size)
        assertTrue(secondGroup.steps[0] is ActivityStep.Thinking)
        assertTrue(secondGroup.steps[1] is ActivityStep.Tool)
        assertTrue(secondGroup.steps[1].isRunning)
        assertNotEquals(firstGroup.key, secondGroup.key)
    }

    @Test
    fun `whitespace-only text segments do not split a tool group`() {
        val t1 = ToolExecutionItem(callId = "c1", toolName = "run_command", summary = "cmd1", inputPreview = "echo 1", isRunning = false)
        val t2 = ToolExecutionItem(callId = "c2", toolName = "run_command", summary = "cmd2", inputPreview = "echo 2", isRunning = false)

        val msg = ChatMessage(
            id = "m2",
            role = "assistant",
            tools = listOf(t1, t2),
            segments = listOf(
                ChatSegment(id = "tool_c1", kind = ChatMessage.SEGMENT_TOOL, toolCallId = "c1"),
                ChatSegment(id = "x_1", kind = ChatMessage.SEGMENT_TEXT, text = "   \n  "),
                ChatSegment(id = "tool_c2", kind = ChatMessage.SEGMENT_TOOL, toolCallId = "c2"),
            ),
        )

        val blocks = buildLocalTimelineBlocks(msg, hideThinking = false)
        assertEquals(1, blocks.size)
        val group = blocks[0] as AssistantTimelineBlock.ActivityGroup
        assertEquals(2, group.steps.size)
    }

    @Test
    fun `group key stays stable as additional steps stream into the same group`() {
        val t1 = ToolExecutionItem(callId = "c1", toolName = "run_command", summary = "ls", inputPreview = "ls", isRunning = true)
        val msg1 = ChatMessage(
            id = "m3",
            role = "assistant",
            isStreaming = true,
            tools = listOf(t1),
            segments = listOf(ChatSegment(id = "tool_c1", kind = ChatMessage.SEGMENT_TOOL, toolCallId = "c1")),
        )
        val t2 = ToolExecutionItem(callId = "c2", toolName = "run_command", summary = "pwd", inputPreview = "pwd", isRunning = true)
        val msg2 = msg1.copy(
            tools = listOf(t1.copy(isRunning = false), t2),
            segments = msg1.segments + ChatSegment(id = "tool_c2", kind = ChatMessage.SEGMENT_TOOL, toolCallId = "c2"),
        )

        val group1 = buildLocalTimelineBlocks(msg1, hideThinking = false).single() as AssistantTimelineBlock.ActivityGroup
        val group2 = buildLocalTimelineBlocks(msg2, hideThinking = false).single() as AssistantTimelineBlock.ActivityGroup
        assertEquals(group1.key, group2.key)
        assertEquals(1, group1.steps.size)
        assertEquals(2, group2.steps.size)
    }

    @Test
    fun `hideThinking omits thinking segments cleanly`() {
        val t1 = ToolExecutionItem(callId = "c1", toolName = "web_search", summary = "search", inputPreview = "kotlin", isRunning = false)
        val msg = ChatMessage(
            id = "m4",
            role = "assistant",
            tools = listOf(t1),
            segments = listOf(
                ChatSegment(id = "t_0", kind = ChatMessage.SEGMENT_THINKING, text = "secret thought"),
                ChatSegment(id = "tool_c1", kind = ChatMessage.SEGMENT_TOOL, toolCallId = "c1"),
                ChatSegment(id = "x_2", kind = ChatMessage.SEGMENT_TEXT, text = "Here are the results."),
            ),
        )

        val blocks = buildLocalTimelineBlocks(msg, hideThinking = true)
        assertEquals(2, blocks.size)
        val group = blocks[0] as AssistantTimelineBlock.ActivityGroup
        assertEquals(1, group.steps.size)
        assertTrue(group.steps.single() is ActivityStep.Tool)
    }

    @Test
    fun `legacy message without segments groups thinking and tools before content`() {
        val t1 = ToolExecutionItem(callId = "c1", toolName = "run_command", summary = "a", inputPreview = "ls", isRunning = false)
        val t2 = ToolExecutionItem(callId = "c2", toolName = "run_command", summary = "b", inputPreview = "pwd", isRunning = false)
        val msg = ChatMessage(
            id = "legacy",
            role = "assistant",
            thinking = "Thinking...",
            content = "Done!",
            tools = listOf(t1, t2),
            segments = emptyList(),
        )

        val blocks = buildLocalTimelineBlocks(msg, hideThinking = false)
        assertEquals(2, blocks.size)
        val group = blocks[0] as AssistantTimelineBlock.ActivityGroup
        assertEquals(3, group.steps.size)
        assertEquals("Done!", (blocks[1] as AssistantTimelineBlock.Text).text)
    }

    @Test
    fun `remote timeline groups consecutive reasoning and tools split by text`() {
        val remoteMsg = RemoteChatMessage(
            id = "rm1",
            type = "assistant",
            isStreaming = true,
            parts = listOf(
                RemoteMessagePart.Reasoning(ordinal = 0, text = "Checking repo"),
                RemoteMessagePart.ToolCall(id = "rt1", name = "bash", status = "completed", inputSummary = "git status"),
                RemoteMessagePart.ToolCall(id = "rt2", name = "read", status = "completed", inputSummary = "README.md"),
                RemoteMessagePart.Text(ordinal = 1, text = "Here is what I found."),
                RemoteMessagePart.ToolCall(id = "rt3", name = "bash", status = "running", inputSummary = "npm test"),
                RemoteMessagePart.ToolCall(id = "rt4", name = "bash", status = "streaming", inputSummary = "git diff"),
            ),
        )

        val blocks = buildRemoteTimelineBlocks(remoteMsg)
        assertEquals(3, blocks.size)

        val g1 = blocks[0] as AssistantTimelineBlock.ActivityGroup
        assertEquals(3, g1.steps.size)
        assertFalse(g1.steps.any { it.isRunning })

        val txt = blocks[1] as AssistantTimelineBlock.Text
        assertEquals("Here is what I found.", txt.text)

        val g2 = blocks[2] as AssistantTimelineBlock.ActivityGroup
        assertEquals(2, g2.steps.size)
        assertTrue(g2.steps.all { it.isRunning })
    }

    @Test
    fun `headline and subtitle reflect live running state and finished summaries`() {
        val cmd1 = ActivityStep.Tool(key = "1", toolName = "run_command", title = "git status", isRunning = false, exitCode = 0)
        val cmd2Running = ActivityStep.Tool(key = "2", toolName = "run_command", title = "./gradlew test", isRunning = true)

        val runningSteps = listOf(cmd1, cmd2Running)
        assertEquals("Running command…", buildGroupHeadline(runningSteps, cmd2Running, runningCount = 1))
        assertEquals("./gradlew test", buildGroupSubtitle(runningSteps, cmd2Running))

        val finishedSteps = listOf(cmd1, cmd2Running.copy(isRunning = false, exitCode = 0))
        assertEquals("Ran 2 commands", buildGroupHeadline(finishedSteps, activeStep = null, runningCount = 0))
        assertEquals("./gradlew test", buildGroupSubtitle(finishedSteps, activeStep = null))

        val mixedSteps = listOf(
            ActivityStep.Thinking(key = "t0", text = "Let me check"),
            cmd1,
            ActivityStep.Tool(key = "3", toolName = "read_file", title = "ChatScreen.kt", isRunning = false, exitCode = 0),
        )
        assertEquals("Ran 2 actions", buildGroupHeadline(mixedSteps, activeStep = null, runningCount = 0))
        assertEquals("1 thought · ChatScreen.kt", buildGroupSubtitle(mixedSteps, activeStep = null))
    }
}

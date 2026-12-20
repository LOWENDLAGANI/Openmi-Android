package com.minetallest.openmi

import com.minetallest.openmi.agent.DiffLineKind
import com.minetallest.openmi.agent.LiveCursorAction
import com.minetallest.openmi.agent.LiveDiffEngine
import com.minetallest.openmi.agent.LiveFileStatus
import com.minetallest.openmi.agent.LiveViewController
import com.minetallest.openmi.agent.SwarmController
import com.minetallest.openmi.agent.SwarmMemberStatus
import com.minetallest.openmi.agent.SwarmPostKind
import com.minetallest.openmi.agent.SwarmRole
import com.minetallest.openmi.agent.SwarmSpec
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class SwarmAndLiveViewTest {

    @Test
    fun swarmToolSchemasMatchBackendMcpRegex() {
        val backendRegex = Regex("""^mcp__[A-Za-z0-9_-]+__[A-Za-z0-9_-]+$""")
        val allSchemas = SwarmSpec.coordinatorToolSchemas() + SwarmSpec.workerToolSchemas()
        assertTrue(allSchemas.isNotEmpty())
        allSchemas.forEach { schema ->
            val name = schema["function"]!!.jsonObject["name"]!!.jsonPrimitive.content
            assertTrue("Tool name $name must match backend mcp__ regex", backendRegex.matches(name))
        }
    }

    @Test
    fun swarmControllerTracksMembersMentionsAndLifecycle() {
        val ctrl = SwarmController()
        ctrl.startSwarm("Build Auth Flow", "openmi-default")
        assertTrue(ctrl.session.value.isActive)
        assertEquals(1, ctrl.session.value.members.size)

        val w1 = ctrl.registerMember("UI Worker!", SwarmRole.WORKER, listOf("src/ui"), "openmi-default", "Build login UI")
        val w2 = ctrl.registerMember("ui-worker", SwarmRole.WORKER, listOf("src/api"), "openmi-default", "Build API")
        val v1 = ctrl.registerMember("verifier", SwarmRole.VERIFIER, emptyList(), "openmi-default", "Verify changes")

        assertEquals("ui-worker", w1.name)
        assertEquals("ui-worker-2", w2.name)
        assertEquals("verifier", v1.name)
        assertEquals(4, ctrl.session.value.members.size)

        val post = ctrl.postToBoard(w1.name, "Finished login screen, @verifier please check @coordinator", SwarmPostKind.UPDATE)
        assertEquals(listOf("verifier", "coordinator"), post.mentions)

        ctrl.updateMember(w1.name, status = SwarmMemberStatus.DONE, activeFile = "Login.kt", incrementTools = true)
        val statusText = ctrl.formatStatusForAgent()
        assertTrue(statusText.contains("@ui-worker"))
        assertTrue(statusText.contains("Login.kt"))

        ctrl.finishSwarm(wasCancelled = false)
        assertFalse(ctrl.session.value.isActive)
        assertTrue(ctrl.session.value.members.all { it.status == SwarmMemberStatus.DONE })
    }

    @Test
    fun liveDiffEngineComputesAccurateLineDiffs() {
        val before = "line1\nline2\nline3\nline4"
        val after = "line1\nline2-edited\nline2b\nline3\nline4"
        val diff = LiveDiffEngine.compute(before, after)

        assertEquals(2, diff.addedCount)
        assertEquals(1, diff.removedCount)
        assertEquals(2, diff.firstChangedNewLine)
        assertTrue(diff.lines.any { it.kind == DiffLineKind.REMOVED && it.text == "line2" })
        assertTrue(diff.lines.any { it.kind == DiffLineKind.ADDED && it.text == "line2-edited" })
        assertTrue(diff.lines.any { it.kind == DiffLineKind.ADDED && it.text == "line2b" })
    }

    @Test
    fun liveViewControllerTracksMultiAgentCursorsAndEdits() {
        val dir = createTempDirectory("openmi-live-test").toFile()
        try {
            val file = File(dir, "Main.kt")
            file.writeText("fun main() {\n    println(\"hi\")\n}\n")

            val live = LiveViewController()
            live.onRunStarted(dir, agentName = "coordinator", colorArgb = SwarmSpec.colorForIndex(0))
            assertTrue(live.state.value.isLive)

            live.onFileWriteOrEdit(
                agentName = "ui-worker",
                role = SwarmRole.WORKER,
                colorArgb = SwarmSpec.colorForIndex(1),
                file = file,
                workspaceDir = dir,
                beforeText = "fun main() {\n    println(\"hi\")\n}\n",
                afterText = "fun main() {\n    println(\"hello swarm\")\n}\n",
                isNewFile = false,
            )

            val st = live.state.value
            assertEquals(1, st.totalEdits)
            assertEquals(file.absolutePath, st.activeFilePath)
            val snap = st.activeFile!!
            assertEquals(LiveFileStatus.EDITING, snap.status)
            assertEquals(1, snap.addedCount)
            assertEquals(1, snap.removedCount)
            assertEquals(LiveCursorAction.TYPING, st.cursors["ui-worker"]?.actionKind)

            live.onToolStarted("c1", "verifier", SwarmRole.VERIFIER, SwarmSpec.colorForIndex(2), "run_command", "Run", "./gradlew test")
            live.onToolLiveOutput("c1", "Running tests...\n")
            live.onToolFinished("c1", "BUILD SUCCESSFUL", 0)
            assertEquals(1, live.state.value.totalCommands)
            assertEquals(0, live.state.value.entries.last().exitCode)

            live.onRunFinished()
            assertFalse(live.state.value.isLive)
        } finally {
            dir.deleteRecursively()
        }
    }
}

package com.minetallest.openmi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.ToolExecutionItem
import com.minetallest.openmi.remote.RemoteChatMessage
import com.minetallest.openmi.remote.RemoteMessagePart
import kotlinx.coroutines.delay

/**
 * A single non-text AI step (thinking block or tool/command execution) rendered
 * either standalone or combined inside an [AssistantTimelineBlock.ActivityGroup].
 */
sealed interface ActivityStep {
    val key: String
    val isRunning: Boolean
    val isError: Boolean
    val isTimedOut: Boolean
    val previewLine: String

    data class Thinking(
        override val key: String,
        val text: String,
        val isStreaming: Boolean = false,
    ) : ActivityStep {
        override val isRunning: Boolean get() = isStreaming
        override val isError: Boolean get() = false
        override val isTimedOut: Boolean get() = false
        override val previewLine: String
            get() = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
    }

    data class Tool(
        override val key: String,
        val toolName: String,
        val title: String,
        val toolLabel: String = "",
        val inputPreview: String = "",
        val output: String = "",
        val progressLog: String = "",
        val exitCode: Int? = null,
        override val isRunning: Boolean = false,
        override val isTimedOut: Boolean = false,
        val timeoutSec: Int = 0,
        val subRequests: Int = 0,
        val isMonospaceTitle: Boolean = false,
        val isRemoteError: Boolean = false,
        val statusBadgeOverride: String? = null,
    ) : ActivityStep {
        override val isError: Boolean
            get() = isRemoteError || (!isTimedOut && !isRunning && exitCode != null && exitCode != 0)

        val isCommandTool: Boolean
            get() = toolName.lowercase() in COMMAND_TOOL_NAMES

        override val previewLine: String
            get() = if (toolLabel.isNotBlank() && title.isNotBlank() && title != toolLabel) {
                "$toolLabel: $title"
            } else {
                title.ifBlank { toolLabel.ifBlank { toolName } }
            }
    }
}

/**
 * Chronological UI blocks for an assistant message.
 * Consecutive non-text steps (thinking + tool calls) are merged into a single [ActivityGroup],
 * while any non-blank AI response [Text] closes the current group and starts a fresh group
 * if more steps occur afterwards.
 */
sealed interface AssistantTimelineBlock {
    val key: String

    data class Text(
        override val key: String,
        val text: String,
    ) : AssistantTimelineBlock

    data class ActivityGroup(
        override val key: String,
        val steps: List<ActivityStep>,
    ) : AssistantTimelineBlock
}

private val COMMAND_TOOL_NAMES = setOf(
    "run_command",
    "bash",
    "shell",
    "terminal",
    "exec",
    "command",
)

internal fun ToolExecutionItem.toActivityStep(): ActivityStep.Tool = ActivityStep.Tool(
    key = "tool_$callId",
    toolName = toolName,
    title = inputPreview.ifBlank { summary },
    inputPreview = inputPreview,
    output = output,
    progressLog = progressLog,
    exitCode = exitCode,
    isRunning = isRunning,
    isTimedOut = timedOut,
    timeoutSec = timeoutSec,
    subRequests = subRequests,
    isMonospaceTitle = toolName == "run_command",
)

/**
 * Builds chronological timeline blocks for a local Android [ChatMessage].
 * Whitespace-only text segments are ignored so they do not spuriously split a tool batch.
 */
fun buildLocalTimelineBlocks(
    msg: ChatMessage,
    hideThinking: Boolean,
): List<AssistantTimelineBlock> {
    val blocks = mutableListOf<AssistantTimelineBlock>()
    val pending = mutableListOf<ActivityStep>()

    fun flushPending() {
        if (pending.isEmpty()) return
        blocks += AssistantTimelineBlock.ActivityGroup(
            key = "${msg.id}:group:${pending.first().key}",
            steps = pending.toList(),
        )
        pending.clear()
    }

    if (msg.segments.isNotEmpty()) {
        val toolById = msg.tools.associateBy { it.callId }
        val renderedToolIds = mutableSetOf<String>()
        val anyToolRunning = msg.tools.any { it.isRunning }

        msg.segments.forEachIndexed { idx, seg ->
            val segKey = "${msg.id}:${seg.id.ifBlank { idx.toString() }}"
            when (seg.kind) {
                ChatMessage.SEGMENT_THINKING -> {
                    if (!hideThinking && seg.text.isNotBlank()) {
                        val isActivelyThinking = msg.isStreaming && idx == msg.segments.lastIndex && !anyToolRunning
                        pending += ActivityStep.Thinking(
                            key = segKey,
                            text = seg.text,
                            isStreaming = isActivelyThinking,
                        )
                    }
                }
                ChatMessage.SEGMENT_TOOL -> {
                    toolById[seg.toolCallId]?.let { tool ->
                        renderedToolIds += tool.callId
                        pending += tool.toActivityStep()
                    }
                }
                ChatMessage.SEGMENT_TEXT -> {
                    if (seg.text.isNotBlank()) {
                        flushPending()
                        blocks += AssistantTimelineBlock.Text(
                            key = segKey,
                            text = seg.text.trim(),
                        )
                    }
                }
            }
        }

        // Defensive fallback for any tool not referenced in segments
        msg.tools.forEach { tool ->
            if (tool.callId !in renderedToolIds) {
                pending += tool.toActivityStep()
            }
        }
        flushPending()
    } else {
        // Legacy fallback for messages saved before inline segments existed
        if (!hideThinking && msg.thinking.isNotBlank()) {
            pending += ActivityStep.Thinking(
                key = "${msg.id}:thinking",
                text = msg.thinking,
                isStreaming = msg.isStreaming && msg.content.isBlank() && msg.tools.isEmpty(),
            )
        }
        msg.tools.forEach { tool ->
            pending += tool.toActivityStep()
        }
        flushPending()

        if (msg.content.isNotBlank()) {
            blocks += AssistantTimelineBlock.Text(
                key = "${msg.id}:content",
                text = msg.content,
            )
        }
    }

    return blocks
}

/**
 * Builds chronological timeline blocks for a Remote PC [RemoteChatMessage].
 * Consecutive reasoning + tool call parts merge into an expandable activity column,
 * split cleanly whenever the assistant outputs non-blank response text.
 */
fun buildRemoteTimelineBlocks(message: RemoteChatMessage): List<AssistantTimelineBlock> {
    val blocks = mutableListOf<AssistantTimelineBlock>()
    val pending = mutableListOf<ActivityStep>()

    fun flushPending() {
        if (pending.isEmpty()) return
        blocks += AssistantTimelineBlock.ActivityGroup(
            key = "${message.id}:rgroup:${pending.first().key}",
            steps = pending.toList(),
        )
        pending.clear()
    }

    val anyToolRunning = message.parts.any {
        it is RemoteMessagePart.ToolCall && (it.status == "running" || it.status == "streaming")
    }

    if (message.parts.isNotEmpty()) {
        message.parts.forEachIndexed { idx, part ->
            when (part) {
                is RemoteMessagePart.Reasoning -> {
                    if (part.text.isNotBlank()) {
                        val isStreaming = message.isStreaming && idx == message.parts.lastIndex && !anyToolRunning
                        pending += ActivityStep.Thinking(
                            key = "${message.id}:r_${part.ordinal}_$idx",
                            text = part.text,
                            isStreaming = isStreaming,
                        )
                    }
                }
                is RemoteMessagePart.ToolCall -> {
                    val isRunning = part.status == "running" || part.status == "streaming"
                    val isErr = part.status == "error"
                    val hasInput = part.inputSummary.isNotBlank()
                    val isCmd = part.name.lowercase() in COMMAND_TOOL_NAMES
                    pending += ActivityStep.Tool(
                        key = "${message.id}:t_${part.id}",
                        toolName = part.name,
                        toolLabel = if (hasInput) part.name else "",
                        title = part.inputSummary.ifBlank { part.name },
                        inputPreview = part.inputSummary,
                        output = part.errorMessage ?: part.outputSummary,
                        isRunning = isRunning,
                        isRemoteError = isErr,
                        isMonospaceTitle = isCmd,
                        statusBadgeOverride = when (part.status) {
                            "streaming" -> "streaming"
                            "running" -> "running"
                            "error" -> "error"
                            else -> "ok"
                        },
                    )
                }
                is RemoteMessagePart.Text -> {
                    if (part.text.isNotBlank()) {
                        flushPending()
                        blocks += AssistantTimelineBlock.Text(
                            key = "${message.id}:x_${part.ordinal}_$idx",
                            text = part.text,
                        )
                    }
                }
            }
        }
        flushPending()
    } else if (message.text.isNotBlank()) {
        blocks += AssistantTimelineBlock.Text(
            key = "${message.id}:text",
            text = message.text,
        )
    }

    return blocks
}

/**
 * Renders an [AssistantTimelineBlock.ActivityGroup]:
 * - Single step -> renders as a standalone compact card.
 * - 2+ steps -> renders as a collapsible expandable column with live progress preview
 *   on the header and compact tappable nested step rows inside one shared card.
 */
@Composable
fun ActivityGroupView(
    group: AssistantTimelineBlock.ActivityGroup,
    fontScale: Float = LocalFontScale.current,
) {
    if (group.steps.isEmpty()) return
    if (group.steps.size == 1) {
        when (val only = group.steps.first()) {
            is ActivityStep.Thinking -> SingleThinkingCard(step = only, fontScale = fontScale)
            is ActivityStep.Tool -> SingleToolCard(step = only)
        }
        return
    }
    ExpandableActivityGroupCard(group = group, fontScale = fontScale)
}

@Composable
private fun ExpandableActivityGroupCard(
    group: AssistantTimelineBlock.ActivityGroup,
    fontScale: Float,
) {
    val cs = MaterialTheme.colorScheme
    val vm = LocalVm.current
    var expanded by remember(group.key) { mutableStateOf(false) }

    val steps = group.steps
    val activeStep = steps.lastOrNull { it.isRunning }
    val runningCount = steps.count { it.isRunning }
    val hasRunning = activeStep != null
    val completedCount = steps.count { !it.isRunning }
    val errorCount = steps.count { it.isError }
    val timeoutCount = steps.count { it.isTimedOut }

    // Live elapsed timer for an active run_command with a configured timeout
    val activeTool = activeStep as? ActivityStep.Tool
    var elapsedSec by remember(activeTool?.key) { mutableIntStateOf(0) }
    LaunchedEffect(activeTool?.key, activeTool?.isRunning) {
        if (activeTool != null && activeTool.isRunning && activeTool.toolName == "run_command") {
            elapsedSec = 0
            while (true) {
                delay(1000)
                elapsedSec++
            }
        }
    }

    val statusColor = when {
        hasRunning -> {
            if (activeTool != null && activeTool.timeoutSec > 0 && elapsedSec >= (activeTool.timeoutSec * 3) / 4) {
                Caution
            } else {
                cs.primary
            }
        }
        errorCount > 0 -> cs.error
        timeoutCount > 0 -> Caution
        else -> Safe
    }

    val headline = remember(steps, activeStep, runningCount) {
        buildGroupHeadline(steps, activeStep, runningCount)
    }
    val subtitle = remember(steps, activeStep, errorCount, timeoutCount) {
        buildGroupSubtitle(steps, activeStep)
    }
    val subtitleIsMono = when {
        activeTool != null -> activeTool.isCommandTool
        activeStep == null -> {
            val highlight = steps.lastOrNull { it.isError || it.isTimedOut }
                ?: steps.lastOrNull { it is ActivityStep.Tool }
            (highlight as? ActivityStep.Tool)?.isCommandTool == true
        }
        else -> false
    }

    val badgeText = when {
        hasRunning && activeTool != null && activeTool.toolName == "run_command" && activeTool.timeoutSec > 0 ->
            "${elapsedSec}s/${activeTool.timeoutSec}s"
        hasRunning -> "${(completedCount + 1).coerceAtMost(steps.size)}/${steps.size}"
        errorCount > 0 -> "$errorCount err"
        timeoutCount > 0 -> "timeout"
        else -> "${steps.size} steps"
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cs.surfaceContainer,
        border = BorderStroke(
            width = 1.dp,
            color = statusColor.copy(alpha = if (hasRunning || errorCount > 0 || timeoutCount > 0) 0.34f else 0.24f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(MaterialTheme.motionScheme.fastSpatialSpec()),
    ) {
        Column(Modifier.fillMaxWidth()) {
            // Group Header (collapsed live summary + tap to expand/collapse)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .springClick(RoundedCornerShape(16.dp)) {
                        vm?.haptic(H.SELECTION)
                        expanded = !expanded
                    }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(statusColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (hasRunning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 1.8.dp,
                            color = statusColor,
                        )
                    } else {
                        Icon(
                            imageVector = when {
                                errorCount > 0 -> Sym.ErrorOutline
                                timeoutCount > 0 -> Sym.Timer
                                else -> Sym.CheckCircle
                            },
                            contentDescription = null,
                            tint = statusColor,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!expanded && subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = if (subtitleIsMono) FontFamily.Monospace else FontFamily.Default,
                            ),
                            color = if (hasRunning) cs.onSurface.copy(alpha = 0.82f) else cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Surface(
                    shape = Pill,
                    color = statusColor.copy(alpha = 0.12f),
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }

                Icon(
                    imageVector = if (expanded) Sym.ExpandLess else Sym.ExpandMore,
                    contentDescription = if (expanded) "Collapse steps" else "Expand steps",
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            if (hasRunning) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = statusColor,
                    trackColor = statusColor.copy(alpha = 0.14f),
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
                exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        thickness = 0.75.dp,
                        color = cs.outlineVariant.copy(alpha = 0.35f),
                    )
                    steps.forEachIndexed { idx, step ->
                        if (idx > 0) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = cs.outlineVariant.copy(alpha = 0.22f),
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                        }
                        when (step) {
                            is ActivityStep.Thinking -> NestedThinkingRow(step = step, fontScale = fontScale)
                            is ActivityStep.Tool -> NestedToolRow(step = step)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NestedThinkingRow(
    step: ActivityStep.Thinking,
    fontScale: Float,
) {
    val cs = MaterialTheme.colorScheme
    val vm = LocalVm.current
    var expanded by remember(step.key) { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .springClick(RoundedCornerShape(10.dp)) {
                    vm?.haptic(H.SELECTION)
                    expanded = !expanded
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(cs.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                if (step.isStreaming) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(11.dp),
                        strokeWidth = 1.6.dp,
                        color = cs.primary,
                    )
                } else {
                    Icon(
                        imageVector = Sym.Psychology,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }

            Text(
                text = if (step.isStreaming) "Thinking…" else "Thinking",
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )

            if (!expanded && step.previewLine.isNotBlank()) {
                Text(
                    text = step.previewLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }

            Icon(
                imageVector = if (expanded) Sym.ExpandLess else Sym.ExpandMore,
                contentDescription = null,
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(15.dp),
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
            exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = cs.surfaceContainerLowest,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            ) {
                SelectionContainer {
                    Text(
                        text = step.text.trim(),
                        style = MaterialTheme.typography.bodySmall.copy(
                            lineHeight = (18f * fontScale).sp,
                        ),
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun NestedToolRow(step: ActivityStep.Tool) {
    val cs = MaterialTheme.colorScheme
    val vm = LocalVm.current
    var expanded by remember(step.key) { mutableStateOf(false) }

    var elapsedSec by remember(step.key) { mutableIntStateOf(0) }
    LaunchedEffect(step.key, step.isRunning) {
        if (step.isRunning && step.toolName == "run_command") {
            elapsedSec = 0
            while (true) {
                delay(1000)
                elapsedSec++
            }
        }
    }

    val statusColor = toolStatusColor(step, elapsedSec, cs)
    val badgeText = toolBadgeText(step, elapsedSec)

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .springClick(RoundedCornerShape(10.dp)) {
                    vm?.haptic(H.SELECTION)
                    expanded = !expanded
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(statusColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                if (step.isRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(11.dp),
                        strokeWidth = 1.6.dp,
                        color = statusColor,
                    )
                } else {
                    Icon(
                        imageVector = toolStepIcon(step),
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }

            if (step.toolLabel.isNotBlank()) {
                Text(
                    text = step.toolLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    maxLines = 1,
                )
                Text(
                    text = step.title,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = if (step.isMonospaceTitle) FontFamily.Monospace else FontFamily.Default,
                    ),
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Text(
                    text = step.title,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = if (step.isMonospaceTitle) FontFamily.Monospace else FontFamily.Default,
                    ),
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall,
                color = statusColor,
                maxLines = 1,
            )

            Icon(
                imageVector = if (expanded) Sym.ExpandLess else Sym.ExpandMore,
                contentDescription = null,
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(15.dp),
            )
        }

        if (step.isRunning) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .height(1.5.dp),
                color = statusColor,
                trackColor = statusColor.copy(alpha = 0.14f),
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
            exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
        ) {
            ToolStepDetailBody(
                step = step,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            )
        }
    }
}

/** Standalone compact card when a single Thinking block appears on its own. */
@Composable
internal fun SingleThinkingCard(
    step: ActivityStep.Thinking,
    fontScale: Float,
) {
    val cs = MaterialTheme.colorScheme
    val vm = LocalVm.current
    var expanded by remember(step.key) { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(MaterialTheme.motionScheme.fastSpatialSpec()),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .springClick(RoundedCornerShape(14.dp)) {
                    vm?.haptic(H.SELECTION)
                    expanded = !expanded
                }
                .padding(horizontal = 12.dp, vertical = 9.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (step.isStreaming) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 1.8.dp,
                        color = cs.primary,
                    )
                } else {
                    Icon(Sym.Psychology, null, tint = cs.primary, modifier = Modifier.size(15.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (step.isStreaming) "Thinking…" else "Thinking",
                    style = MaterialTheme.typography.labelMediumEmphasized,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (expanded) Sym.ExpandLess else Sym.ExpandMore,
                    null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
            AnimatedVisibility(expanded) {
                SelectionContainer {
                    Text(
                        step.text.trim(),
                        style = MaterialTheme.typography.bodySmall.copy(
                            lineHeight = (19f * fontScale).sp,
                        ),
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

/** Standalone compact tool/command card when only 1 tool runs before AI text. */
@Composable
internal fun SingleToolCard(step: ActivityStep.Tool) {
    val cs = MaterialTheme.colorScheme
    val vm = LocalVm.current
    var expanded by remember(step.key) { mutableStateOf(false) }

    var elapsedSec by remember(step.key) { mutableIntStateOf(0) }
    LaunchedEffect(step.key, step.isRunning) {
        if (step.isRunning && step.toolName == "run_command") {
            elapsedSec = 0
            while (true) {
                delay(1000)
                elapsedSec++
            }
        }
    }

    val statusColor = toolStatusColor(step, elapsedSec, cs)
    val badgeText = toolBadgeText(step, elapsedSec)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.28f)),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(MaterialTheme.motionScheme.fastSpatialSpec()),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .springClick(RoundedCornerShape(14.dp)) {
                        vm?.haptic(H.SELECTION)
                        expanded = !expanded
                    }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(statusColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (step.isRunning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 1.8.dp,
                            color = statusColor,
                        )
                    } else {
                        Icon(
                            imageVector = toolStepIcon(step),
                            contentDescription = null,
                            tint = statusColor,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }

                if (step.toolLabel.isNotBlank()) {
                    Text(
                        text = step.toolLabel,
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                        maxLines = 1,
                    )
                    Text(
                        text = step.title,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = if (step.isMonospaceTitle) FontFamily.Monospace else FontFamily.Default,
                        ),
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Text(
                        text = step.title,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = if (step.isMonospaceTitle) FontFamily.Monospace else FontFamily.Default,
                        ),
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }

                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                )

                Icon(
                    if (expanded) Sym.ExpandLess else Sym.ExpandMore,
                    null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }

            if (step.isRunning) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = statusColor,
                    trackColor = statusColor.copy(alpha = 0.14f),
                )
            }

            AnimatedVisibility(expanded) {
                ToolStepDetailBody(
                    step = step,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun ToolStepDetailBody(
    step: ActivityStep.Tool,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (step.inputPreview.isNotBlank()) {
            Text(
                step.inputPreview,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                ),
                color = cs.onSurfaceVariant,
            )
        }
        if (step.progressLog.isNotBlank()) {
            var logOpen by remember(step.key) { mutableStateOf(step.isRunning) }
            val steps = step.progressLog.lines().count { it.isNotBlank() }
            Text(
                (if (logOpen) "▾ " else "▸ ") + "Progress log ($steps steps)",
                style = MaterialTheme.typography.labelSmall,
                color = cs.primary,
                modifier = Modifier.springClick(RoundedCornerShape(6.dp)) { logOpen = !logOpen },
            )
            if (logOpen) {
                Text(
                    step.progressLog.trimEnd(),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    ),
                    color = cs.onSurfaceVariant,
                )
            }
        }
        if (step.output.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = cs.surfaceContainerLowest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                SelectionContainer {
                    Text(
                        step.output.take(4000),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        ),
                        color = if (step.isRemoteError) cs.error else cs.onSurface.copy(alpha = 0.9f),
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(8.dp),
                    )
                }
            }
        }
        if (step.subRequests > 0) {
            Text(
                "${step.subRequests} request${if (step.subRequests == 1) "" else "s"} billed",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
        }
        if (step.inputPreview.isBlank() && step.progressLog.isBlank() && step.output.isBlank() && step.subRequests == 0) {
            Text(
                if (step.isRunning) "Waiting for output…" else "No output",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
    }
}

internal fun buildGroupHeadline(
    steps: List<ActivityStep>,
    activeStep: ActivityStep?,
    runningCount: Int,
): String {
    if (activeStep != null) {
        if (runningCount > 1) return "Running $runningCount actions…"
        return when (activeStep) {
            is ActivityStep.Thinking -> "Thinking…"
            is ActivityStep.Tool -> when {
                activeStep.isCommandTool -> "Running command…"
                activeStep.toolName == "spawn_agent" -> "Running sub-agent…"
                activeStep.toolName == "web_search" || activeStep.toolName == "websearch" -> "Searching web…"
                activeStep.toolName == "web_fetch" || activeStep.toolName == "webfetch" -> "Fetching page…"
                activeStep.toolName == "mcp__openmi__browser" || activeStep.toolName == "browser" -> "Browsing…"
                activeStep.toolName == "ask_user" -> "Waiting for input…"
                else -> "Running actions…"
            }
        }
    }

    val tools = steps.filterIsInstance<ActivityStep.Tool>()
    val thoughts = steps.count { it is ActivityStep.Thinking }
    if (tools.isEmpty()) {
        return if (thoughts == 1) "Thought" else "$thoughts thoughts"
    }
    if (tools.all { it.isCommandTool }) {
        return "Ran ${tools.size} ${if (tools.size == 1) "command" else "commands"}"
    }
    return "Ran ${tools.size} ${if (tools.size == 1) "action" else "actions"}"
}

internal fun buildGroupSubtitle(
    steps: List<ActivityStep>,
    activeStep: ActivityStep?,
): String {
    if (activeStep != null) {
        return activeStep.previewLine.ifBlank {
            if (activeStep is ActivityStep.Thinking) "Reasoning…" else "Working…"
        }
    }
    val highlight = steps.lastOrNull { it.isError || it.isTimedOut }
        ?: steps.lastOrNull { it is ActivityStep.Tool }
        ?: steps.lastOrNull()
    val preview = highlight?.previewLine.orEmpty()
    val thoughts = steps.count { it is ActivityStep.Thinking }
    val tools = steps.count { it is ActivityStep.Tool }
    return when {
        tools > 0 && thoughts > 0 && preview.isNotBlank() ->
            "$thoughts ${if (thoughts == 1) "thought" else "thoughts"} · $preview"
        preview.isNotBlank() -> preview
        thoughts > 0 -> "$thoughts ${if (thoughts == 1) "thought" else "thoughts"}"
        else -> ""
    }
}

private fun toolStatusColor(
    step: ActivityStep.Tool,
    elapsedSec: Int,
    cs: androidx.compose.material3.ColorScheme,
): Color = when {
    step.isTimedOut -> Caution
    step.isRunning -> if (step.timeoutSec > 0 && elapsedSec >= (step.timeoutSec * 3) / 4) Caution else cs.primary
    step.isError -> cs.error
    else -> Safe
}

private fun toolStepIcon(step: ActivityStep.Tool): ImageVector = when {
    step.isTimedOut -> Sym.Timer
    step.isError -> Sym.ErrorOutline
    step.isCommandTool -> Sym.Terminal
    step.toolName == "spawn_agent" -> Sym.TravelExplore
    step.toolName == "web_search" || step.toolName == "websearch" -> Sym.Search
    step.toolName == "web_fetch" || step.toolName == "webfetch" -> Sym.TravelExplore
    step.toolName == "mcp__openmi__browser" || step.toolName == "browser" -> Sym.Public
    step.toolName == "ask_user" -> Sym.HelpOutline
    else -> Sym.Build
}

private fun toolBadgeText(step: ActivityStep.Tool, elapsedSec: Int): String {
    if (step.statusBadgeOverride != null) return step.statusBadgeOverride
    return when {
        step.isRunning && step.toolName == "run_command" && step.timeoutSec > 0 -> "${elapsedSec}s/${step.timeoutSec}s"
        step.isRunning && step.toolName == "spawn_agent" ->
            "${step.progressLog.lines().count { it.isNotBlank() }} steps"
        step.isRunning && step.toolName == "web_search" -> "searching"
        step.isRunning && step.toolName == "web_fetch" -> "fetching"
        step.isRunning && (step.toolName == "mcp__openmi__browser" || step.toolName == "browser") -> "browsing"
        step.isRunning && step.toolName == "ask_user" -> "waiting"
        step.isRunning -> "…"
        step.isTimedOut -> "timeout"
        step.exitCode != null && step.exitCode != 0 -> "exit ${step.exitCode}"
        step.isRemoteError -> "error"
        else -> "ok"
    }
}

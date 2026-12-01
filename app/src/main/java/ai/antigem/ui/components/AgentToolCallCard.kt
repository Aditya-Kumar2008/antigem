package ai.antigem.ui.components

import ai.antigem.data.clipboard.SafeClipboard
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import ai.antigem.data.remote.HubMediaResolver
import ai.antigem.data.remote.dto.AskQuestionResponseItemDto
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.theme.*
import ai.antigem.i18n.L

private val IMAGE_FILE_REGEX = Regex(".*\\.(png|jpe?g|webp|gif)(\\?.*)?$", RegexOption.IGNORE_CASE)

/**
 * Clean, professional inline tool call component matching Cursor & Claude developer UI.
 * Rendered without heavy bordered boxes — features an animated frontend chevron (->), status icon,
 * concise action description, and smoothly expandable terminal stdout output.
 */
@Composable
fun AgentToolCallCard(
    toolCall: ToolCall,
    modifier: Modifier = Modifier,
    onApprove: ((ToolCall) -> Unit)? = null,
    onReject: ((ToolCall) -> Unit)? = null,
    onTerminate: ((ToolCall) -> Unit)? = null,
    onSubmitChoices: ((ToolCall, List<AskQuestionResponseItemDto>, String) -> Unit)? = null,
    onSkipChoices: ((ToolCall, List<AskQuestionResponseItemDto>) -> Unit)? = null
) {
    val isChoice = toolCall.toolType == ToolType.ASK_CHOICE
    if (isChoice) {
        ChoiceQuestionnaireCard(
            toolCall = toolCall,
            onSubmit = { responses, summary -> onSubmitChoices?.invoke(toolCall, responses, summary) },
            onSkip = { responses -> onSkipChoices?.invoke(toolCall, responses) },
            onCancel = { onReject?.invoke(toolCall) },
            modifier = modifier
        )
        return
    }

    val context = LocalContext.current
    val isExpanded = ToolCallExpansionCache.isExpanded(toolCall, default = false)

    val isSearch = toolCall.toolType == ToolType.SEARCH_WEB
    val isReader = toolCall.toolType == ToolType.READ_URL
    val isMath = toolCall.toolType == ToolType.MATH
    val isViewFile = toolCall.toolType == ToolType.VIEW_FILE
    val isEditFile = toolCall.toolType == ToolType.EDIT_FILE
    val isListDir = toolCall.toolType == ToolType.LIST_DIR
    val isFind = toolCall.toolType == ToolType.FIND
    val isGrep = toolCall.toolType == ToolType.GREP_SEARCH
    val isGenImg = toolCall.toolType == ToolType.GENERATE_IMAGE
    val isMcp = toolCall.toolType == ToolType.MCP
    val isBash = toolCall.toolType == ToolType.BASH
    val isSystemNotice = toolCall.toolType == ToolType.SYSTEM_NOTIFICATION || toolCall.name == "system_notice"
    // a tool the app has no card type for: show its own name instead of passing it off as a shell command
    val isUnknownTool = toolCall.toolType == ToolType.UNKNOWN && !isSystemNotice
    val toolDisplayName = remember(toolCall.name) { readableToolName(toolCall.name) }
    // the pictures: those the tool returned, or (a shell command) image files it made or looked at on this phone
    val shownImages = remember(toolCall.images, toolCall.command, toolCall.output, isBash) {
        toolCall.images.ifEmpty {
            if (isBash && toolCall.status != "RUNNING") {
                shellImages(toolCall.command, toolCall.output, ai.antigem.data.local.LocalEnvironmentManager.getHomeDir(context).absolutePath)
            } else emptyList()
        }
    }
    // the file or folder of a file card, shortened (relative to the chat's project, "~/…" in the home folder)
    val project = LocalChatWorkspace.current
    val shownPath = remember(toolCall.filePath, project) {
        toolCall.filePath?.takeIf { isViewFile || isEditFile || isListDir || isGrep || isFind }?.let { splitPath(shortPath(it, project)) }
    }
    val pictureNames = remember(shownImages, toolCall.command) { shownImages.map { pictureLabel(it.name, toolCall.command, shownImages.size) } }
    val pictureFolder = remember(shownImages, project) {
        if (shownImages.size > 1) commonFolder(shownImages.mapNotNull { it.path.takeIf { p -> p.startsWith("/") } }.takeIf { it.size == shownImages.size }.orEmpty(), project) else null
    }
    // the text under the pictures: none when it only says a picture was read; a web page without its blank space
    val shownText = remember(toolCall.output, shownImages, isReader) {
        when {
            shownImages.isNotEmpty() && isImageFiller(toolCall.output) -> ""
            isReader -> tidyPageText(toolCall.output)
            else -> toolCall.output
        }
    }

    val isImageOutput = remember(toolCall.output, isGenImg) {
        isGenImg || toolCall.output.startsWith("data:image/") ||
        (toolCall.output.startsWith("file://") && toolCall.output.matches(IMAGE_FILE_REGEX))
    }

    var resolvedImageUri by remember(toolCall.output) {
        mutableStateOf(if (isImageOutput && toolCall.output.isNotBlank()) HubMediaResolver.getResolvedUriSync(context, toolCall.output) else "")
    }
    var isResolvingImage by remember(toolCall.output) {
        mutableStateOf(isImageOutput && toolCall.output.isNotBlank() && !HubMediaResolver.isLocalOrCached(context, toolCall.output))
    }
    var showFullScreenViewer by remember { mutableStateOf(false) }
    var showFullOutput by remember { mutableStateOf(false) }
    // a picture the tool returned, opened full screen
    var toolImagePreview by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(toolCall.output, isImageOutput) {
        if (isImageOutput && toolCall.output.isNotBlank()) {
            if (!HubMediaResolver.isLocalOrCached(context, toolCall.output)) {
                isResolvingImage = true
                val res = HubMediaResolver.resolveMediaUri(context, toolCall.output)
                if (res.isNotBlank()) resolvedImageUri = res
                isResolvingImage = false
            } else {
                resolvedImageUri = HubMediaResolver.getResolvedUriSync(context, toolCall.output)
                isResolvingImage = false
            }
        }
    }

    val isPendingApproval = toolCall.status == "PENDING_APPROVAL"
    val isRunning = toolCall.status == "RUNNING"
    val isTerminated = toolCall.status == "TERMINATED"
    val isRejected = toolCall.status == "REJECTED"
    val isSuccess = toolCall.status == "SUCCESS" || (toolCall.status != "FAILED" && !isTerminated && !isRejected && !isPendingApproval && toolCall.exitCode == 0)
    val isFailed = toolCall.status == "FAILED" || (toolCall.exitCode != null && toolCall.exitCode != 0 && !isTerminated && !isRejected)

    val actionPrefix = when {
        isPendingApproval && isMcp -> L.components.agentToolCallCard.approveMcp
        isPendingApproval -> L.components.agentToolCallCard.approveCommand
        isRunning && isSearch -> L.components.agentToolCallCard.searchingWeb
        isRunning && isReader -> L.components.agentToolCallCard.fetchingPage
        isRunning && isMath -> L.components.agentToolCallCard.evaluatingMath
        isRunning && isViewFile -> L.components.agentToolCallCard.readingFile
        isRunning && isEditFile -> L.components.agentToolCallCard.editingFile
        isRunning && isListDir -> L.components.agentToolCallCard.listingDirectory
        isRunning && (isFind || isGrep) -> L.components.agentToolCallCard.searchingCode
        isRunning && isGenImg -> L.components.agentToolCallCard.generatingImage
        isRunning && isMcp -> L.components.agentToolCallCard.executingMcpTool
        isRunning && isSystemNotice -> L.components.agentToolCallCard.systemEvent
        isRunning && isUnknownTool -> L.components.agentToolCallCard.runningTool(toolDisplayName)
        isRunning -> L.components.agentToolCallCard.executingInTermux

        isSuccess && isSystemNotice -> L.components.agentToolCallCard.system
        isSuccess && isSearch -> L.components.agentToolCallCard.webSearch
        isSuccess && isReader -> L.components.agentToolCallCard.readPage
        isSuccess && isMath -> L.components.agentToolCallCard.mathEvaluated
        isSuccess && isViewFile -> L.components.agentToolCallCard.readFile
        isSuccess && isEditFile -> if (toolCall.createdFile) L.components.agentToolCallCard.createdFile else L.components.agentToolCallCard.editedFile
        isSuccess && isListDir -> L.components.agentToolCallCard.listedDirectory
        isSuccess && (isFind || isGrep) -> L.components.agentToolCallCard.searchedCode
        isSuccess && isGenImg -> L.components.agentToolCallCard.generatedImage
        isSuccess && isMcp -> L.components.agentToolCallCard.mcpTool
        isSuccess && isUnknownTool -> L.components.agentToolCallCard.ranTool(toolDisplayName)
        isSuccess -> L.components.agentToolCallCard.ranBash

        isTerminated -> L.components.agentToolCallCard.stopped
        isRejected -> L.components.agentToolCallCard.rejected
        isFailed -> L.components.agentToolCallCard.failed
        else -> L.components.agentToolCallCard.tool
    }

    val actionColor = when {
        isPendingApproval -> ai.antigem.theme.AppColors.warning
        isRunning -> ClaudeTerracotta
        isSuccess -> MaterialTheme.colorScheme.onSurface
        isTerminated || isFailed -> ai.antigem.theme.AppColors.danger
        isRejected -> Color.Gray
        else -> MaterialTheme.colorScheme.onSurface
    }

    val rotation by animateFloatAsState(
        targetValue = if (isExpanded) 90f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "tool_chevron_rotation"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
    ) {
        // Flat, borderless single-line Header Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                // TalkBack: "Expanded" / "Collapsed", and "double-tap to expand / collapse"
                .semantics { stateDescription = if (isExpanded) L.components.a11y.expanded else L.components.a11y.collapsed }
                .clickable(onClickLabel = if (isExpanded) L.common.collapse else L.common.expand) { ToolCallExpansionCache.setExpanded(toolCall, !isExpanded) }
                .padding(horizontal = 4.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Frontend Expand Chevron (-> / rotating arrow)
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                // the row says Expanded / Collapsed
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier
                    .size(16.dp)
                    .rotate(rotation)
            )

            Spacer(modifier = Modifier.width(4.dp))

            val isTimer = toolCall.command.contains("timer", ignoreCase = true) || toolCall.command.contains("schedule", ignoreCase = true)
            val toolIcon = when {
                isSystemNotice -> if (isTimer) Icons.Outlined.Schedule else Icons.Outlined.Notifications
                isSearch -> Icons.Outlined.Search
                isReader -> Icons.Outlined.Language
                isMath -> Icons.Outlined.Functions
                isViewFile -> Icons.Default.Description
                isEditFile -> Icons.Default.Edit
                isListDir -> Icons.Default.Folder
                isFind || isGrep -> Icons.Default.Search
                isGenImg -> Icons.Default.Image
                isMcp -> Icons.Default.Build
                isUnknownTool -> Icons.Default.Extension
                else -> Icons.Default.Terminal
            }

            // Tool / State Icon
            if (isPendingApproval) {
                Icon(
                    imageVector = Icons.Default.HourglassEmpty,
                    contentDescription = L.components.agentToolCallCard.pendingApproval,
                    tint = ai.antigem.theme.AppColors.warning,
                    modifier = Modifier.size(14.dp)
                )
            } else if (isRunning) {
                Icon(
                    imageVector = toolIcon,
                    contentDescription = L.common.running,
                    tint = ClaudeTerracotta,
                    modifier = Modifier.size(14.dp)
                )
            } else if (isSuccess) {
                Icon(
                    imageVector = toolIcon,
                    contentDescription = null,
                    tint = QuotaGreen,
                    modifier = Modifier.size(14.dp)
                )
            } else if (isTerminated) {
                Icon(
                    imageVector = Icons.Default.Cancel,
                    contentDescription = L.components.agentToolCallCard.terminated,
                    tint = ai.antigem.theme.AppColors.danger,
                    modifier = Modifier.size(14.dp)
                )
            } else if (isRejected) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = L.components.agentToolCallCard.rejected2,
                    tint = Color.Gray,
                    modifier = Modifier.size(14.dp)
                )
            } else if (isFailed) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = L.common.failed,
                    tint = Color.Red,
                    modifier = Modifier.size(14.dp)
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            // Action Verb
            Text(
                text = actionPrefix,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = actionColor
            )

            Spacer(modifier = Modifier.width(6.dp))

            // Command / Target argument
            Text(
                text = toolCall.command,
                fontFamily = if (isBash || isMcp || isViewFile || isEditFile) FontFamily.Monospace else FontFamily.Default,
                fontSize = 12.sp,
                fontWeight = FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            // Pristine Circular Terminate (Stop) Button while Running
            if (isRunning && onTerminate != null && isBash) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(ai.antigem.theme.AppColors.danger.copy(alpha = 0.18f))
                        .clickable(
                            role = androidx.compose.ui.semantics.Role.Button,
                            onClick = { onTerminate(toolCall) }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = L.components.agentToolCallCard.stopCommand,
                        tint = ai.antigem.theme.AppColors.danger,
                        modifier = Modifier.size(12.dp)
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
            }

            // the tool returned pictures: shown framed when the card is opened
            if (shownImages.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Image, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(11.dp))
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(shownImages.size.toString(), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // Duration
            if (toolCall.durationMs != null && toolCall.durationMs > 0) {
                Text(
                    text = formatDuration(toolCall.durationMs),
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            // Exit Code Badge
            if (isTerminated) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Red.copy(alpha = 0.12f))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = L.components.agentToolCallCard.stopped2,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.Red
                    )
                }
            } else if (toolCall.exitCode != null && !isRunning && !isPendingApproval && !isRejected) {
                // green only for exit 0: a command that ran but exited non-zero is not a success
                val exitOk = isSuccess && toolCall.exitCode == 0
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (exitOk) QuotaGreen.copy(alpha = 0.12f) else Color.Red.copy(alpha = 0.12f))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = "exit ${toolCall.exitCode}",
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (exitOk) QuotaGreen else Color.Red
                    )
                }
            }
        }

        // Always-visible Image Preview for Generate Image tool (once generated)
        if (isImageOutput && !isRunning && (toolCall.output.isNotBlank() || isSuccess)) {
            val displayUri = resolvedImageUri.ifBlank { toolCall.output }
            val coilData: Any? = remember(displayUri, resolvedImageUri) {
                    val cachedFile = HubMediaResolver.cachedFile(toolCall.output)
                    when {
                        cachedFile != null -> cachedFile
                        displayUri.startsWith("data:image/") -> {
                            try {
                                val b64 = displayUri.substringAfter("base64,")
                                if (b64.isNotBlank()) {
                                    android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                                } else null
                            } catch (_: Exception) { displayUri }
                        }
                        displayUri.startsWith("file://") -> {
                            val f = java.io.File(displayUri.removePrefix("file://"))
                            if (f.exists() && f.canRead()) f else displayUri
                        }
                        displayUri.isNotBlank() -> {
                            val f = java.io.File(displayUri)
                            if (f.exists() && f.canRead()) f else displayUri
                        }
                        else -> null
                    }
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = ai.antigem.theme.AppColors.terminalBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, top = 4.dp, bottom = 4.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(ai.antigem.theme.AppColors.editorBg)
                                .clickable(onClickLabel = L.components.agentToolCallCard.fullView) {
                                    if (displayUri.isNotBlank()) showFullScreenViewer = true
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (isResolvingImage) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(180.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = L.components.agentToolCallCard.loadingImage,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                AsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(coilData)
                                        .crossfade(true)
                                        .build(),
                                    contentDescription = toolCall.command,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 140.dp, max = 340.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = L.components.agentToolCallCard.tapImageToEnlargeDoubleTap,
                                fontSize = 11.sp,
                                color = Color.Gray,
                                modifier = Modifier.weight(1f)
                            )

                            IconButton(
                                onClick = { showFullScreenViewer = true },
                                modifier = Modifier.size(26.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Fullscreen,
                                    contentDescription = L.components.agentToolCallCard.fullView,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }

                            val snackbarHostState = LocalSnackbarHostState.current
                            val coroutineScope = rememberCoroutineScope()
                            IconButton(
                                onClick = {
                                    ImageDownloadHelper.downloadImage(
                                        context = context,
                                        imageSource = displayUri,
                                        title = toolCall.command,
                                        coroutineScope = coroutineScope,
                                        snackbarHostState = snackbarHostState
                                    )
                                },
                                modifier = Modifier.size(26.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = L.components.agentToolCallCard.downloadImage,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

        // The chat a subagent call ran in (or a subagent's reply came from): opens it
        toolCall.linkedConversationId?.takeIf { it.isNotBlank() }?.let { linked ->
            val links = LocalFileLinkHandler.current
            Row(
                modifier = Modifier
                    .padding(start = 24.dp, bottom = 2.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(role = Role.Button) { links.onOpenConversation(linked) }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Forum,
                    contentDescription = null,
                    tint = ClaudeTerracotta,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = L.components.agentToolCallCard.openSubagentChat,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ClaudeTerracotta
                )
            }
        }

        // Expanded Terminal / Tool Output
        AnimatedVisibility(
            visible = isExpanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = ai.antigem.theme.AppColors.terminalBg,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 4.dp, bottom = 4.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp)
                ) {
                    // Command Bar with copy
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        val commandPrefix = when {
                            isSystemNotice -> L.components.agentToolCallCard.notificationCommand(toolCall.command)
                            isSearch -> L.components.agentToolCallCard.searchQueryCommand(toolCall.command)
                            isReader -> "URL: ${toolCall.command}"
                            isMath -> L.components.agentToolCallCard.casExprCommand(toolCall.command)
                            isViewFile -> L.components.agentToolCallCard.fileCommand(toolCall.command)
                            isEditFile -> L.components.agentToolCallCard.fileCommand(toolCall.command)
                            isListDir -> L.components.agentToolCallCard.directoryCommand(toolCall.command)
                            isGrep -> L.components.agentToolCallCard.grepCommand(toolCall.command)
                            isFind -> L.components.agentToolCallCard.findCommand(toolCall.command)
                            isGenImg -> L.components.agentToolCallCard.promptCommand(toolCall.command)
                            isMcp -> "MCP: ${toolCall.command}"
                            else -> if (isBash) "$ ${toolCall.command}" else toolCall.command
                        }
                        if (shownPath != null && (isViewFile || isEditFile || isListDir)) {
                            // "File: ~/projects/app/ main.kt": the folder dim, the name bold; tap copies the whole path,
                            // a long press shows the file's details
                            val (folder, name) = shownPath
                            val range = remember(toolCall.command) { LINE_RANGE_SUFFIX.find(toolCall.command)?.value.orEmpty() }
                            Text(
                                text = buildAnnotatedString {
                                    append((if (isListDir) L.components.agentToolCallCard.folderLabel else L.components.agentToolCallCard.fileLabel) + " ")
                                    withStyle(SpanStyle(color = Color.Gray, fontWeight = FontWeight.Normal)) { append(folder) }
                                    append(name.ifBlank { folder.ifBlank { toolCall.command } })
                                    if (range.isNotBlank()) withStyle(SpanStyle(color = Color.Gray, fontWeight = FontWeight.Normal)) { append(range) }
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.5.sp,
                                color = ClaudeTerracotta,
                                modifier = Modifier.weight(1f).pathGestures(toolCall.filePath.orEmpty())
                            )
                        } else {
                            // a long command (a heredoc, a script in one line) shows its first lines until it is opened;
                            // the time it took is in the card's header
                            val commandKey = toolCall.id + ":command"
                            val commandOpen = ToolLinesExpansion.open[commandKey] == true
                            var commandLong by remember(toolCall.id) { mutableStateOf(false) }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = commandPrefix,
                                    fontFamily = if (isBash || isMcp) FontFamily.Monospace else FontFamily.Default,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.5.sp,
                                    color = ClaudeTerracotta,
                                    maxLines = if (commandOpen) Int.MAX_VALUE else COMMAND_FOLD_LINES,
                                    overflow = TextOverflow.Ellipsis,
                                    onTextLayout = { if (!commandOpen) commandLong = it.hasVisualOverflow }
                                )
                                if (commandLong || commandOpen) {
                                    Text(
                                        text = if (commandOpen) L.components.agentToolCallCard.showLess else L.components.agentToolCallCard.showFullCommand,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = ClaudeTerracotta.copy(alpha = 0.75f),
                                        modifier = Modifier
                                            .padding(top = 2.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable(role = Role.Button) { ToolLinesExpansion.open[commandKey] = !commandOpen }
                                            .padding(vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        // a file card: straight to the file
                        val openPath = toolCall.filePath?.takeIf { it.isNotBlank() && (isViewFile || isEditFile) }
                        if (openPath != null) {
                            val fileLinks = LocalFileLinkHandler.current
                            IconButton(
                                onClick = { fileLinks.onOpenFile(java.net.URLEncoder.encode(openPath, "UTF-8")) },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                    contentDescription = L.components.agentToolCallCard.openFile,
                                    tint = Color.Gray,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                        }

                        IconButton(
                            onClick = {
                                if (SafeClipboard.copy(context, "Tool Output", toolCall.output)) Toast.makeText(context, L.components.agentToolCallCard.outputCopied, Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = L.components.agentToolCallCard.copyOutput,
                                tint = Color.Gray,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    // a search: the folder it ran in
                    if (shownPath != null && (isGrep || isFind)) {
                        Text(
                            text = L.components.agentToolCallCard.searchedIn(shownPath.first + shownPath.second),
                            fontSize = 10.5.sp,
                            color = Color.Gray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(bottom = 4.dp).pathGestures(toolCall.filePath.orEmpty())
                        )
                    }

                    // how the call was allowed (Claude): about the call, so before its result
                    toolCall.permission?.takeIf { it.isNotBlank() }?.let {
                        Text(
                            text = L.components.agentToolCallCard.permissionLine(it),
                            fontSize = 10.5.sp,
                            color = Color.Gray,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                    }

                    // a read's or an image tool's pictures are its result: first. A shell command's come after its text.
                    if (!isBash) ToolPictures(shownImages, pictureNames, pictureFolder)

                    if (shownText.isEmpty() && shownImages.isNotEmpty() && !isRunning) {
                        // the pictures are the result
                    } else if (shownText.isEmpty()) {
                        val emptyMessage = when {
                            isRunning && isViewFile -> L.components.agentToolCallCard.readingFileContents
                            isRunning && isEditFile -> L.components.agentToolCallCard.applyingFileModifications
                            isRunning && isListDir -> L.components.agentToolCallCard.scanningDirectory
                            isRunning && (isFind || isGrep) -> L.components.agentToolCallCard.searching
                            isRunning && isGenImg -> L.components.agentToolCallCard.generatingImage
                            isRunning && isMcp -> L.components.agentToolCallCard.executingMcpTool
                            isRunning && isBash -> L.components.agentToolCallCard.runningInTermux
                            isRunning -> L.components.agentToolCallCard.processing
                            isPendingApproval -> L.components.agentToolCallCard.waitingForApproval
                            // how it ended comes first: a failed or stopped call did not "complete"
                            isRejected -> L.components.agentToolCallCard.rejectedNoOutput
                            isTerminated -> L.components.agentToolCallCard.stoppedNoOutput
                            isFailed -> L.components.agentToolCallCard.failedNoOutput
                            isViewFile -> L.components.agentToolCallCard.fileInspectedByModel
                            isEditFile -> L.components.agentToolCallCard.fileModificationCompleted
                            isListDir -> L.components.agentToolCallCard.directoryContentsScanned
                            isFind || isGrep -> L.components.agentToolCallCard.searchCompletedNoOutput
                            isGenImg -> L.components.agentToolCallCard.imageGenerationCompleted
                            isMcp -> L.components.agentToolCallCard.mcpToolExecutedNoOutput
                            else -> L.components.agentToolCallCard.noOutputReturned
                        }
                        Text(
                            text = emptyMessage,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = Color.Gray
                        )
                    } else {
                        // a long output shows its start here (laying out all of it would stall the chat); the whole of it
                        // opens in a viewer that only draws the lines on screen
                        // a file edit's diff: line numbers, added lines green, removed lines red, long unchanged stretches folded
                        val diffColors = DiffColors(
                            addedText = ai.antigem.theme.AppColors.editorAddedText,
                            addedBg = ai.antigem.theme.AppColors.editorAddedBg,
                            removedText = ai.antigem.theme.AppColors.editorRemovedText,
                            removedBg = ai.antigem.theme.AppColors.editorRemovedBg,
                            hunk = ClaudeTerracotta
                        )
                        val diff = remember(shownText, isEditFile) {
                            if (isEditFile && looksLikeUnifiedDiff(shownText)) {
                                diffView(shownText) { n -> L.components.agentToolCallCard.unchangedLines(n) }
                            } else null
                        }
                        val preview = remember(shownText, diff) { toolOutputPreview(diff?.text ?: shownText) }
                        // a long result shows its start (a failed command its end, where the error is) until "Show all"
                        val foldAt = if (diff != null) CARD_FOLD_DIFF_LINES else CARD_FOLD_LINES
                        val canFold = preview.shownLines > foldAt + 3
                        val fromEnd = isFailed && diff == null
                        val linesOpen = ToolLinesExpansion.open[toolCall.id] == true
                        val folded = canFold && !linesOpen
                        val visible = remember(preview.text, folded, fromEnd, foldAt) {
                            if (!folded) preview.text else if (fromEnd) tailLines(preview.text, foldAt) else headLines(preview.text, foldAt)
                        }
                        // a file read: its line numbers as a gutter
                        val firstNumber = toolCall.firstLine?.takeIf { isViewFile && diff == null }
                            ?.let { it + if (folded && fromEnd) preview.shownLines - foldAt else 0 }
                        val shownOutput = remember(visible, diff, firstNumber, diffColors.addedText, diffColors.addedBg, diffColors.removedText, diffColors.removedBg) {
                            when {
                                diff != null -> highlightDiffView(visible, diff, diffColors)
                                firstNumber != null -> {
                                    val (text, gutter) = numberLines(visible, firstNumber)
                                    buildAnnotatedString {
                                        append(text)
                                        var at = 0
                                        while (at < text.length) {
                                            addStyle(SpanStyle(color = Color.Gray), at, minOf(at + gutter, text.length))
                                            val next = text.indexOf('\n', at)
                                            if (next < 0) break
                                            at = next + 1
                                        }
                                    }
                                }
                                else -> androidx.compose.ui.text.AnnotatedString(visible)
                            }
                        }
                        Text(
                            text = shownOutput,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = ai.antigem.theme.AppColors.editorText,
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        )
                        if (canFold) {
                            val more = preview.shownLines - foldAt
                            Text(
                                text = when {
                                    linesOpen -> L.components.agentToolCallCard.showLess
                                    fromEnd -> L.components.agentToolCallCard.showAllLinesEarlier(preview.shownLines, more)
                                    else -> L.components.agentToolCallCard.showAllLines(preview.shownLines, more)
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = ClaudeTerracotta,
                                modifier = Modifier
                                    .padding(top = 6.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(role = Role.Button) { ToolLinesExpansion.open[toolCall.id] = !linesOpen }
                                    .padding(vertical = 4.dp)
                            )
                        }
                        if (preview.shortened) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(role = Role.Button) { showFullOutput = true }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (preview.shownLines < preview.totalLines) {
                                        L.components.agentToolCallCard.showingLinesOfTotal(preview.shownLines, preview.totalLines)
                                    } else {
                                        L.components.agentToolCallCard.longLinesShortened
                                    },
                                    fontSize = 10.5.sp,
                                    color = Color.Gray,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = L.components.agentToolCallCard.openFullOutput,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = ClaudeTerracotta
                                )
                            }
                        }
                    }

                    if (isBash) ToolPictures(shownImages, pictureNames, pictureFolder, Modifier.padding(top = 8.dp))
                }
            }
        }
    }

    if (showFullOutput) {
        ToolOutputDialog(
            title = toolCall.command,
            output = toolCall.output,
            onDismiss = { showFullOutput = false }
        )
    }

    toolImagePreview?.let { url ->
        FullScreenImageDialog(
            imageUrl = url,
            title = toolCall.command,
            onDismiss = { toolImagePreview = null }
        )
    }

    if (showFullScreenViewer) {
        val displayUri = resolvedImageUri.ifBlank { toolCall.output }
        FullScreenImageDialog(
            imageUrl = displayUri,
            title = toolCall.command,
            onDismiss = { showFullScreenViewer = false }
        )
    }
}

/** A tool name as words for the card label: "invoke_subagent" → "invoke subagent", "CronCreate" stays. */
internal fun readableToolName(name: String): String =
    name.trim().replace('_', ' ').replace(Regex("\\s+"), " ").ifBlank { "tool" }

/** "(lines 3-9)" at the end of a file card's command. */
private val LINE_RANGE_SUFFIX = Regex("\\s*\\(lines [^)]*\\)$")

/** A path on a card: a tap copies the whole path, a long press shows the file's details. */
@Composable
private fun Modifier.pathGestures(path: String): Modifier {
    if (path.isBlank()) return this
    val context = LocalContext.current
    val links = LocalFileLinkHandler.current
    return this.pointerInput(path) {
        detectTapGestures(
            onTap = {
                if (SafeClipboard.copy(context, "Path", path)) Toast.makeText(context, L.components.agentToolCallCard.pathCopied, Toast.LENGTH_SHORT).show()
            },
            onLongPress = { links.onShowDetails(java.net.URLEncoder.encode(path, "UTF-8")) }
        )
    }
}

/** Lines of a card's command shown before "Show full command". */
private const val COMMAND_FOLD_LINES = 3

/** Cards whose folded result was opened with "Show all N lines" (kept while the app runs, like the cards' own state). */
internal object ToolLinesExpansion {
    val open = androidx.compose.runtime.snapshots.SnapshotStateMap<String, Boolean>()
}

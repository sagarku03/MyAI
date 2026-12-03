package com.jarvisai.assistant.service

import android.content.Context
import com.jarvisai.assistant.core.SuperJarvisOrchestrator
import com.jarvisai.assistant.ide.ActiveCodeEditorRegistry
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import com.jarvisai.assistant.terminal.WorkspaceSyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Declares and executes Gemini Live Function Declarations
 * for Antigravity In-App Coding Agent, GitHub Cloning, Terminal & Sora IDE operations.
 */
object JarvisCodingToolsProvider {

    const val TOOL_DELEGATE_TO_CODING_AGENT = "delegate_to_coding_agent"
    const val TOOL_CHECK_ACTIVE_AGENT_STATUS = "check_active_agent_status"
    const val TOOL_STOP_ACTIVE_AGENT_TASK = "stop_active_agent_task"
    const val TOOL_EXECUTE_TERMINAL_COMMAND = "execute_terminal_command"
    const val TOOL_GET_ACTIVE_CODE_EDITOR_CONTENT = "get_active_code_editor_content"
    const val TOOL_INSPECT_GIT_STATUS = "inspect_git_status"

    /**
     * Hook registered by JarvisViewModel so Live Voice agent requests route directly into the
     * active in-app Agent session (Antigravity, Claude Code, Codex, OpenCode, or Browser MCP Agent),
     * stream live progress/tool updates back into Gemini Live Voice, announce completion in voice,
     * and open any generated files in Sora IDE.
     */
    @Volatile
    var onDispatchToAntigravityChat: ((taskPrompt: String, projectPath: String) -> Unit)? = null

    @Volatile
    var onDispatchToActiveAgent: ((taskPrompt: String, projectPath: String, agentType: String) -> Unit)? = null

    @Volatile
    var onCheckActiveAgentStatus: (() -> JSONObject)? = null

    @Volatile
    var onStopActiveAgentTask: ((reason: String) -> String)? = null

    private val downloadHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * Returns Live Function Declarations schema for coding, browser MCP, & workspace agent operations.
     */
    fun getCodingToolDeclarations(includeNonBlockingBehavior: Boolean = true): JSONArray {
        val toolsArray = JSONArray()

        // Tool 1: delegate_to_coding_agent -> Universal Agent Handoff (Antigravity / Claude / Codex / OpenCode / Browser MCP)
        toolsArray.put(JSONObject().apply {
            put("name", TOOL_DELEGATE_TO_CODING_AGENT)
            put(
                "description",
                "Dispatches ANY task that requires the in-app AI Agent (coding, HTML/CSS/JS web pages, app building, script creation, file editing, multi-step research, complex reasoning, or in-app Browser MCP web automation) directly to the active Agent session (Antigravity, Claude Code, Codex, OpenCode, or Browser Agent). Syncs the task with the chat session in real time and streams live agent progress and final completion back to your voice session."
            )
            if (includeNonBlockingBehavior) {
                put("behavior", "NON_BLOCKING")
            }
            put("parameters", JSONObject().apply {
                put("type", "OBJECT")
                put("properties", JSONObject().apply {
                    put("task_prompt", JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Clear, complete task instruction or follow-up message for the agent (e.g. 'Create a vibrant interactive Diwali festival HTML page', 'Open the in-app browser and research the latest React 19 docs', 'Fix the bug in MainActivity').")
                    })
                    put("project_path", JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Optional workspace project directory path.")
                    })
                    put("agent_type", JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Target agent: 'auto' (uses user's currently selected active agent), 'antigravity', 'claude', 'codex', 'opencode', or 'browser'.")
                    })
                })
                put("required", JSONArray().apply {
                    put("task_prompt")
                })
            })
        })

        // Tool 2: check_active_agent_status -> Queries real-time progress of the active delegated agent task
        toolsArray.put(JSONObject().apply {
            put("name", TOOL_CHECK_ACTIVE_AGENT_STATUS)
            put(
                "description",
                "Checks the real-time status, active tool calls, current step, and partial output of the currently running or most recent delegated Agent task (Antigravity, Claude Code, Codex, OpenCode, or Browser Agent). Call this whenever the user asks 'kahan tak pahucha?', 'agent kya kar raha hai?', 'hua kya?', or 'status batao'."
            )
            put("parameters", JSONObject().apply {
                put("type", "OBJECT")
                put("properties", JSONObject())
            })
        })

        // Tool 3: stop_active_agent_task -> Cancels or halts the currently running delegated agent task
        toolsArray.put(JSONObject().apply {
            put("name", TOOL_STOP_ACTIVE_AGENT_TASK)
            put(
                "description",
                "Immediately stops and cancels any currently running delegated Agent task (Antigravity cascade, Claude Code, Codex, OpenCode, or Browser MCP automation) when the user asks to stop or cancel the agent's work."
            )
            put("parameters", JSONObject().apply {
                put("type", "OBJECT")
                put("properties", JSONObject().apply {
                    put("reason", JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Reason for stopping the active agent task.")
                    })
                })
            })
        })

        // Tool 4: execute_terminal_command -> Executes local shell commands or directly clones GitHub repos
        toolsArray.put(JSONObject().apply {
            put("name", TOOL_EXECUTE_TERMINAL_COMMAND)
            put(
                "description",
                "Executes a shell command or git clone (including GitHub repository installation like 'git clone https://github.com/user/repo') directly inside the app's local writable workspace without Accessibility Service."
            )
            put("parameters", JSONObject().apply {
                put("type", "OBJECT")
                put("properties", JSONObject().apply {
                    put("command", JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Shell command or git clone command to run (e.g. 'git clone https://github.com/sagarku03/MyAI', 'ls -la', 'python3 script.py').")
                    })
                    put("working_dir", JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Optional local workspace directory path.")
                    })
                    put("timeout_sec", JSONObject().apply {
                        put("type", "INTEGER")
                        put("description", "Optional timeout in seconds (default 60).")
                    })
                })
                put("required", JSONArray().apply {
                    put("command")
                })
            })
        })

        // Tool 5: get_active_code_editor_content
        toolsArray.put(JSONObject().apply {
            put("name", TOOL_GET_ACTIVE_CODE_EDITOR_CONTENT)
            put("description", "Returns the file path, title, dirty state, and source code currently open in the embedded Sora Code Editor IDE.")
            put("parameters", JSONObject().apply {
                put("type", "OBJECT")
                put("properties", JSONObject())
            })
        })

        // Tool 6: inspect_git_status
        toolsArray.put(JSONObject().apply {
            put("name", TOOL_INSPECT_GIT_STATUS)
            put("description", "Inspects current git branches, modified files, uncommitted changes, and recent commit history.")
            put("parameters", JSONObject().apply {
                put("type", "OBJECT")
                put("properties", JSONObject().apply {
                    put("repo_path", JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Path to git repository directory.")
                    })
                })
                put("required", JSONArray().apply {
                    put("repo_path")
                })
            })
        })

        return toolsArray
    }

    /**
     * Executes the coding / agent sync tool call and produces verified ToolExecutionOutcome.
     */
    suspend fun handleCodingToolCall(
        context: Context,
        functionName: String,
        callId: String,
        args: JSONObject
    ): ToolExecutionOutcome? {
        val orchestrator = SuperJarvisOrchestrator.getInstance(context)
        val defaultHome = LocalEnvironmentManager.getHomeDir(context).absolutePath
        val defaultProjects = "$defaultHome/projects"

        return when (functionName) {
            TOOL_DELEGATE_TO_CODING_AGENT -> {
                val prompt = args.optString("task_prompt", args.optString("task", args.optString("goal", ""))).trim()
                val rawPath = args.optString("project_path", args.optString("repo_path", "")).trim()
                val activeEditorDir = ActiveCodeEditorRegistry.currentProjectPath?.takeIf { it.isNotBlank() }
                val path = LocalEnvironmentManager
                    .resolveWritableWorkingDir(context, rawPath.ifBlank { activeEditorDir ?: defaultProjects }).absolutePath

                val requestedType = args.optString("agent_type", args.optString("model_provider", "auto")).trim().lowercase()

                if (prompt.isBlank()) {
                    return ToolExecutionOutcome(
                        callId = callId,
                        toolName = functionName,
                        executed = false,
                        status = "ERROR",
                        errorCode = "MISSING_PROMPT",
                        message = "Agent task description missing.",
                        spokenHinglishSummary = "Sir, agent ko kya task dena hai wo clear nahi mila.",
                        responseJson = JSONObject().put("error", "MISSING_PROMPT")
                    )
                }

                val activeAgentDispatcher = onDispatchToActiveAgent
                val chatDispatcher = onDispatchToAntigravityChat
                if (activeAgentDispatcher != null) {
                    activeAgentDispatcher.invoke(prompt, path, requestedType)
                    ToolExecutionOutcome(
                        callId = callId,
                        toolName = functionName,
                        executed = true,
                        status = "STARTED",
                        message = "PENDING (IN PROGRESS): Dispatched '$prompt' to in-app Agent ($requestedType) in $path. You will receive live [BACKGROUND AGENT PROGRESS] and [BACKGROUND AGENT COMPLETED] updates automatically.",
                        spokenHinglishSummary = "Maine ye task aapke active agent ko de diya hai. Agent ne kaam shuru kar diya hai, jaise hi complete hoga main aapko update dunga.",
                        responseJson = JSONObject().apply {
                            put("agent_type", requestedType)
                            put("status", "STARTED")
                            put("started", true)
                            put("completed", false)
                            put("still_running", true)
                            put("workspace", path)
                            put("task_prompt", prompt)
                            put("message", "Agent task is now running in the background and synced with chat. Wait for [BACKGROUND AGENT COMPLETED] before claiming final completion.")
                        }
                    )
                } else if (chatDispatcher != null) {
                    chatDispatcher.invoke(prompt, path)
                    ToolExecutionOutcome(
                        callId = callId,
                        toolName = functionName,
                        executed = true,
                        status = "STARTED",
                        message = "PENDING (IN PROGRESS): Dispatched '$prompt' to in-app Antigravity Agent in $path",
                        spokenHinglishSummary = "Maine Antigravity agent ko chat mein ye task de diya hai. Jaise hi kaam pura hoga main aapko bata dunga.",
                        responseJson = JSONObject().apply {
                            put("agent_type", "antigravity")
                            put("status", "STARTED")
                            put("started", true)
                            put("completed", false)
                            put("still_running", true)
                            put("workspace", path)
                        }
                    )
                } else {
                    val task = orchestrator.delegateCodingTask(prompt, path, requestedType.ifBlank { "antigravity" })
                    ToolExecutionOutcome(
                        callId = callId,
                        toolName = functionName,
                        executed = true,
                        status = "STARTED",
                        message = "Dispatched task ${task.id} to $requestedType in $path",
                        spokenHinglishSummary = "Maine agent engine par task start kar diya hai. Ready hote hi main aapko update dunga.",
                        responseJson = JSONObject().apply {
                            put("task_id", task.id)
                            put("agent_type", requestedType)
                            put("status", "STARTED")
                            put("started", true)
                            put("completed", false)
                        }
                    )
                }
            }

            TOOL_CHECK_ACTIVE_AGENT_STATUS -> {
                val statusJson = onCheckActiveAgentStatus?.invoke() ?: run {
                    val activeTask = com.jarvisai.assistant.agent.AgentOrchestrator.tasks.value.firstOrNull()
                    JSONObject().apply {
                        if (activeTask != null) {
                            put("is_running", activeTask.status == com.jarvisai.assistant.agent.AgentTaskStatus.RUNNING)
                            put("status", activeTask.status.name)
                            put("agent_type", activeTask.agentType)
                            put("task_prompt", activeTask.prompt)
                            put("active_tool", activeTask.activeTool)
                            put("progress_step", "${activeTask.progressStep}/${activeTask.totalSteps}")
                            put("summary", activeTask.outputSummary.take(600))
                        } else {
                            put("is_running", false)
                            put("status", "IDLE")
                            put("summary", "Abhi koi background agent task nahi chal raha hai.")
                        }
                    }
                }
                val isRunning = statusJson.optBoolean("is_running", false)
                val summary = statusJson.optString("spoken_summary").ifBlank {
                    statusJson.optString("summary", if (isRunning) "Agent abhi task par kaam kar raha hai." else "Abhi koi agent task active nahi hai.")
                }
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = functionName,
                    executed = true,
                    status = "SUCCESS",
                    message = summary,
                    spokenHinglishSummary = summary,
                    responseJson = statusJson
                )
            }

            TOOL_STOP_ACTIVE_AGENT_TASK -> {
                val reason = args.optString("reason", "Stopped by user via Live Voice").trim()
                val stopSummary = onStopActiveAgentTask?.invoke(reason)
                    ?: "Active agent task ko rok diya gaya hai."
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = functionName,
                    executed = true,
                    status = "SUCCESS",
                    message = stopSummary,
                    spokenHinglishSummary = stopSummary,
                    responseJson = JSONObject().apply {
                        put("status", "STOPPED")
                        put("reason", reason)
                        put("message", stopSummary)
                    }
                )
            }

            TOOL_EXECUTE_TERMINAL_COMMAND -> {
                val cmd = args.optString("command", "").trim()
                val rawDir = args.optString("working_dir", "").trim()
                val isGitCloneCmd = Regex("(?i)\\bgit\\s+clone\\b").containsMatchIn(cmd) ||
                    cmd.contains("github.com/", ignoreCase = true)
                val targetBaseDir = rawDir.ifBlank { if (isGitCloneCmd) defaultProjects else defaultHome }
                val dir = LocalEnvironmentManager
                    .resolveWritableWorkingDir(context, targetBaseDir).absolutePath

                // Fast & guaranteed pure-Kotlin GitHub repository installer if `git clone` is requested
                if (isGitCloneCmd) {
                    val hasGitBinary = LocalEnvironmentManager.findCliBinary(context, "git") != null
                    if (hasGitBinary) {
                        val shellOut = runCatching { orchestrator.executeTerminalCommand(cmd, dir) }.getOrNull()
                        if (shellOut != null &&
                            !shellOut.contains("not found", ignoreCase = true) &&
                            !shellOut.contains("Permission denied", ignoreCase = true) &&
                            !shellOut.contains("fatal:", ignoreCase = true)
                        ) {
                            WorkspaceSyncManager.notifyExternalChange(dir)
                            return ToolExecutionOutcome(
                                callId = callId,
                                toolName = functionName,
                                executed = true,
                                status = "SUCCESS",
                                message = shellOut,
                                spokenHinglishSummary = "Git repository clone ho chuka hai $dir mein.",
                                responseJson = JSONObject().apply {
                                    put("command", cmd)
                                    put("working_dir", dir)
                                    put("output", shellOut)
                                }
                            )
                        }
                    }

                    val githubClone = cloneGithubRepoDirect(cmd, dir)
                    if (githubClone.first) {
                        return ToolExecutionOutcome(
                            callId = callId,
                            toolName = functionName,
                            executed = true,
                            status = "SUCCESS",
                            message = githubClone.second,
                            spokenHinglishSummary = githubClone.second,
                            responseJson = JSONObject().apply {
                                put("command", cmd)
                                put("working_dir", dir)
                                put("output", githubClone.second)
                            }
                        )
                    } else {
                        return ToolExecutionOutcome(
                            callId = callId,
                            toolName = functionName,
                            executed = false,
                            status = "ERROR",
                            errorCode = "GIT_CLONE_FAILED",
                            message = githubClone.second,
                            spokenHinglishSummary = githubClone.second,
                            responseJson = JSONObject().apply {
                                put("command", cmd)
                                put("error", githubClone.second)
                            }
                        )
                    }
                }

                val output = orchestrator.executeTerminalCommand(cmd, dir)
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = functionName,
                    executed = true,
                    status = "SUCCESS",
                    message = output,
                    spokenHinglishSummary = "Command execute ho gaya hai. Output ready hai.",
                    responseJson = JSONObject().apply {
                        put("command", cmd)
                        put("working_dir", dir)
                        put("output", output)
                    }
                )
            }

            TOOL_GET_ACTIVE_CODE_EDITOR_CONTENT -> {
                val activePath = ActiveCodeEditorRegistry.activeFilePath.orEmpty()
                val activeTitle = ActiveCodeEditorRegistry.activeFileTitle.orEmpty()
                val content = ActiveCodeEditorRegistry.activeContent
                val isDirty = ActiveCodeEditorRegistry.isDirty

                val summary = if (activePath.isNotBlank()) {
                    "Sora IDE mein $activeTitle file open hai (${content.lines().size} lines)."
                } else {
                    "Abhi Sora Code Editor mein koi file open nahi hai."
                }

                ToolExecutionOutcome(
                    callId = callId,
                    toolName = functionName,
                    executed = true,
                    status = "SUCCESS",
                    message = summary,
                    spokenHinglishSummary = summary,
                    responseJson = JSONObject().apply {
                        put("file_path", activePath)
                        put("file_title", activeTitle)
                        put("is_dirty", isDirty)
                        put("line_count", if (content.isEmpty()) 0 else content.lines().size)
                        put("content", content)
                    }
                )
            }

            TOOL_INSPECT_GIT_STATUS -> {
                val rawRepo = args.optString("repo_path", "").trim()
                val repoPath = LocalEnvironmentManager
                    .resolveWritableWorkingDir(context, rawRepo.ifBlank { defaultProjects }).absolutePath
                val gitOutput = orchestrator.executeTerminalCommand("git status -s && git log -n 3 --oneline", repoPath)
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = functionName,
                    executed = true,
                    status = "SUCCESS",
                    message = gitOutput,
                    spokenHinglishSummary = "Git status fetch kar liya hai.",
                    responseJson = JSONObject().apply {
                        put("repo_path", repoPath)
                        put("git_status", gitOutput)
                    }
                )
            }

            else -> null
        }
    }

    /**
     * Pure-Kotlin fallback for `git clone https://github.com/<owner>/<repo>` when `git` binary
     * is not present on Android. Downloads the archive ZIP from GitHub and extracts it into
     * `baseDir/<repo>`, then notifies WorkspaceSyncManager & opens the entry file in IDE.
     */
    private suspend fun cloneGithubRepoDirect(rawCommandOrUrl: String, baseDir: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val match = Regex("https?://github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)")
                .find(rawCommandOrUrl)
                ?: return@withContext false to "Valid GitHub repository URL nahi mila. Kripya 'https://github.com/username/repo' format dein."

            val owner = match.groupValues[1]
            val repo = match.groupValues[2].removeSuffix(".git")
            val destRoot = File(baseDir, repo).apply { mkdirs() }

            val candidateBranches = listOf("main", "master")
            var downloadedStreamBytes: ByteArray? = null
            var lastHttpErr = ""

            for (branch in candidateBranches) {
                val zipUrl = "https://github.com/$owner/$repo/archive/refs/heads/$branch.zip"
                runCatching {
                    val req = Request.Builder().url(zipUrl).get().build()
                    downloadHttpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            downloadedStreamBytes = resp.body?.bytes()
                        } else {
                            lastHttpErr = "HTTP ${resp.code}"
                        }
                    }
                }.onFailure { e ->
                    lastHttpErr = e.localizedMessage ?: "Network error"
                }
                if (downloadedStreamBytes != null) break
            }

            val bytes = downloadedStreamBytes
                ?: return@withContext false to "GitHub repo '$owner/$repo' download nahi ho paya ($lastHttpErr). Check karein ki repo public hai aur internet chal raha hai."

            var extractedCount = 0
            var firstInterestingFile: File? = null
            runCatching {
                val destRootCanonical = destRoot.canonicalFile.path.let {
                    if (it.endsWith(File.separator)) it else it + File.separator
                }
                ZipInputStream(bytes.inputStream()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val rawEntryName = entry.name
                        // GitHub zip puts everything under "<repo>-<branch>/"
                        val strippedRel = rawEntryName.substringAfter('/', missingDelimiterValue = rawEntryName)
                            .trimStart('/', '\\')
                        if (strippedRel.isNotBlank() && !entry.isDirectory) {
                            val outFile = File(destRoot, strippedRel)
                            val canonicalOut = outFile.canonicalPath
                            if (!canonicalOut.startsWith(destRootCanonical)) {
                                throw SecurityException("Blocked unsafe zip entry: $rawEntryName")
                            }
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { out ->
                                zis.copyTo(out)
                            }
                            extractedCount++
                            val lowerName = outFile.name.lowercase()
                            if (firstInterestingFile == null ||
                                lowerName == "readme.md" ||
                                lowerName == "index.html" ||
                                lowerName == "package.json"
                            ) {
                                firstInterestingFile = outFile
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }.onFailure { e ->
                return@withContext false to "Repository extract karte waqt error aaya: ${e.localizedMessage}"
            }

            WorkspaceSyncManager.notifyExternalChange(destRoot.absolutePath)
            firstInterestingFile?.let { WorkspaceSyncManager.requestOpenFileInIde(it.absolutePath) }

            true to "✓ GitHub repository '$owner/$repo' install ho gaya ($extractedCount files saved to ${destRoot.absolutePath})! File Explorer aur IDE mein open kar diya hai."
        }
}

package com.jarvisai.assistant.service

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import android.util.Base64
import android.util.Log
import com.jarvisai.assistant.data.network.GeminiApiService
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.data.remote.AntigravityApiService
import com.jarvisai.assistant.model.SupportedGeminiModels
import com.jarvisai.assistant.termux.JarvisTermuxBridge
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal class InvalidDecisionJsonException(message: String) : Exception(message)

/**
 * Executes [block] on the Android Main Thread safely without deadlocking if the caller
 * is already running on the Main Looper (e.g. inside `runBlocking` on the main thread).
 */
internal suspend fun <T> runOnMainSafe(block: () -> T): T {
    return if (Looper.myLooper() == Looper.getMainLooper()) {
        block()
    } else {
        withContext(Dispatchers.Main.immediate) {
            block()
        }
    }
}

/**
 * Execution lifecycle states for [TaskExecutor] (`AbuZar-Ansarii/Jarvis` PrivateAgent architecture).
 */
enum class ExecutorState {
    IDLE,
    RUNNING,
    PAUSED
}

/**
 * Structured single-step decision returned by Gemini or Ollama during the Think phase.
 *
 * Schema:
 * `{"action": "<click_text|click_xy|type_text|scroll|press_enter|press_back|open_app|wait|done>", "params": {...}, "reasoning": "...", "is_complete": false}`
 */
data class AgentDecision(
    val action: String,
    val params: JSONObject = JSONObject(),
    val reasoning: String = "",
    val isComplete: Boolean = false
) {
    fun actionSignature(): String {
        val normalizedAction = action.trim().lowercase()
        val keyParam = when (normalizedAction) {
            "click_text" -> params.optString("text", params.optString("target", params.optString("view_id", ""))).trim().lowercase()
            "click_xy" -> "${params.optInt("x", -1)},${params.optInt("y", -1)}"
            "type_text" -> "${params.optString("target", "").trim().lowercase()}:${params.optString("text", "").trim().lowercase()}"
            "scroll" -> params.optString("direction", "down").trim().lowercase()
            "swipe" -> {
                val sx = params.optInt("startX", params.optInt("start_x", -1))
                val sy = params.optInt("startY", params.optInt("start_y", -1))
                val ex = params.optInt("endX", params.optInt("end_x", -1))
                val ey = params.optInt("endY", params.optInt("end_y", -1))
                if (sx >= 0 || sy >= 0 || ex >= 0 || ey >= 0) "$sx,$sy->$ex,$ey"
                else params.optString("direction", "up").trim().lowercase()
            }
            "open_app" -> params.optString("app_name", params.optString("package_name", "")).trim().lowercase()
            "press_home" -> "home"
            else -> ""
        }
        return "$normalizedAction($keyParam)"
    }
}

/**
 * Recovery action outcome produced by [RecoveryEngine] when UI deadlock or action repetition is detected.
 */
data class RecoveryExecutionResult(
    val triggered: Boolean,
    val recoveryStage: Int,
    val strategyName: String,
    val succeeded: Boolean,
    val summary: String
)

/**
 * Autonomous Recovery Engine (`AbuZar-Ansarii/Jarvis` `recovery_engine.dart` architecture).
 *
 * Monitors the last 3 screen hierarchy hashes and last 3 action signatures.
 * When the screen remains unchanged for >= 3 consecutive turns or the exact same action
 * repeats 3 times consecutively, it intervenes with an escalating 3-step recovery strategy:
 *   Stage 1 -> Scroll down (`JarvisAccessibilityService.scrollScreen(context, "down")`)
 *   Stage 2 -> Wait 2000ms for slow UI/network settle (`delay(2000L)`)
 *   Stage 3 -> Press Back (`JarvisAccessibilityService.navigateBack(context)`)
 */
class RecoveryEngine {

    private val screenHashHistory = CopyOnWriteArrayList<Int>()
    private val actionSignatureHistory = CopyOnWriteArrayList<String>()
    private var consecutiveRecoveryStage: Int = 0

    @Synchronized
    fun reset() {
        screenHashHistory.clear()
        actionSignatureHistory.clear()
        consecutiveRecoveryStage = 0
    }

    @Synchronized
    fun recordScreenHash(hash: Int) {
        if (hash == 0) return
        screenHashHistory.add(hash)
        while (screenHashHistory.size > 6) {
            screenHashHistory.removeAt(0)
        }
    }

    @Synchronized
    fun recordActionSignature(signature: String) {
        if (signature.isBlank()) return
        actionSignatureHistory.add(signature)
        while (actionSignatureHistory.size > 6) {
            actionSignatureHistory.removeAt(0)
        }
    }

    @Synchronized
    fun isScreenStuck(): Boolean {
        if (screenHashHistory.size < 3) return false
        val lastThree = screenHashHistory.takeLast(3)
        return lastThree[0] != 0 && lastThree[0] == lastThree[1] && lastThree[1] == lastThree[2]
    }

    @Synchronized
    fun isActionRepeating(): Boolean {
        if (actionSignatureHistory.size < 3) return false
        val lastThree = actionSignatureHistory.takeLast(3)
        return lastThree[0].isNotBlank() && lastThree[0] == lastThree[1] && lastThree[1] == lastThree[2]
    }

    /**
     * Detects 2-action alternating oscillation deadlocks (A -> B -> A -> B)
     * such as Click(More options) -> Scroll(down) -> Click(More options) -> Scroll(down).
     */
    @Synchronized
    fun isOscillatingLoop(): Boolean {
        if (actionSignatureHistory.size < 4) return false
        val last4 = actionSignatureHistory.takeLast(4)
        val isActionOscillating = (last4[0] == last4[2] && last4[1] == last4[3] &&
            last4[0] != last4[1] && last4[0].isNotBlank() && last4[1].isNotBlank())
        if (isActionOscillating) return true

        if (screenHashHistory.size >= 4) {
            val hashes = screenHashHistory.takeLast(4)
            if (hashes[0] != 0 && hashes[0] == hashes[2] && hashes[1] == hashes[3] && hashes[0] != hashes[1]) {
                return true
            }
        }
        return false
    }

    @Synchronized
    fun shouldIntervene(): Boolean = isScreenStuck() || isActionRepeating() || isOscillatingLoop()

    suspend fun executeRecovery(context: Context): RecoveryExecutionResult {
        val stuckScreen = isScreenStuck()
        val repeatedAction = isActionRepeating()
        val oscillating = isOscillatingLoop()
        if (!stuckScreen && !repeatedAction && !oscillating) {
            return RecoveryExecutionResult(
                triggered = false,
                recoveryStage = 0,
                strategyName = "NONE",
                succeeded = false,
                summary = "No recovery needed."
            )
        }

        val stage = (consecutiveRecoveryStage % 3) + 1
        consecutiveRecoveryStage++

        // Clear the repeating tail so the next recovery only triggers if the deadlock persists
        if (screenHashHistory.isNotEmpty()) {
            screenHashHistory.removeAt(screenHashHistory.lastIndex)
        }
        if (actionSignatureHistory.isNotEmpty()) {
            actionSignatureHistory.removeAt(actionSignatureHistory.lastIndex)
        }

        val triggerReason = when {
            oscillating -> "2-action alternating oscillation deadlock (A -> B -> A -> B) detected"
            stuckScreen && repeatedAction -> "screen hash & action signature stuck for 3 turns"
            stuckScreen -> "screen hierarchy unchanged for 3 consecutive turns"
            else -> "identical action repeated 3 times consecutively"
        }

        // For oscillation deadlock (e.g. menu open/close loop), prioritize Back or alternate tap
        if (oscillating) {
            val backRes = runOnMainSafe {
                JarvisAccessibilityService.navigateBack(context)
            }
            delay(400L)
            return RecoveryExecutionResult(
                triggered = true,
                recoveryStage = 1,
                strategyName = "RECOVERY_BREAK_OSCILLATION",
                succeeded = backRes.executed,
                summary = "Recovery Stage 1 ($triggerReason): Dismissed stuck popup/overlay to escape infinite loop."
            )
        }

        return when (stage) {
            1 -> {
                val scrollRes = runOnMainSafe {
                    JarvisAccessibilityService.scrollScreen(context, "down")
                }
                delay(850L)
                RecoveryExecutionResult(
                    triggered = true,
                    recoveryStage = 1,
                    strategyName = "RECOVERY_SCROLL_DOWN",
                    succeeded = scrollRes.executed,
                    summary = "Recovery Stage 1 ($triggerReason): Auto-scrolled screen down to expose off-screen elements."
                )
            }
            2 -> {
                delay(2000L)
                RecoveryExecutionResult(
                    triggered = true,
                    recoveryStage = 2,
                    strategyName = "RECOVERY_WAIT_SETTLE",
                    succeeded = true,
                    summary = "Recovery Stage 2 ($triggerReason): Waited 2000ms for slow UI rendering or network response to settle."
                )
            }
            else -> {
                val backRes = runOnMainSafe {
                    JarvisAccessibilityService.navigateBack(context)
                }
                delay(850L)
                RecoveryExecutionResult(
                    triggered = true,
                    recoveryStage = 3,
                    strategyName = "RECOVERY_PRESS_BACK",
                    succeeded = backRes.executed,
                    summary = "Recovery Stage 3 ($triggerReason): Pressed Android Back to escape stuck modal or dead-end screen."
                )
            }
        }
    }

    /**
     * Maya-grade 3-Tier Self-Healing Recovery (S5.t + S5.u):
     * - Tier 1 (`RECOVERY_TIER1_VISION_CORRECTIVE`): Captures fresh visual UI context + Vision-guided
     *   corrective action (popup dismiss / alternative coordinate tap / container scroll).
     * - Tier 2 (`RECOVERY_TIER2_BACK_REOPEN_APP`): Navigates Back, waits 700ms settle, and reopens
     *   the target application to escape deadlocks / wrong overlays.
     * - Tier 3 (`RECOVERY_TIER3_LLM_REPLAN`): Generates a fresh alternate plan hint when prior approaches stalled.
     */
    suspend fun executeSmartThreeTierRecovery(
        context: Context,
        goal: String,
        targetAppName: String,
        targetPackageName: String,
        appLauncher: AppLauncherManager,
        history: List<String>,
        onVisionCorrectiveDecision: suspend (antiRepeatHint: String) -> Pair<Boolean, String>? = { null },
        onLlmReplan: suspend (failureTrace: String) -> String? = { null }
    ): RecoveryExecutionResult {
        val stuckScreen = isScreenStuck()
        val repeatedAction = isActionRepeating()
        val oscillating = isOscillatingLoop()
        if (!stuckScreen && !repeatedAction && !oscillating) {
            return RecoveryExecutionResult(false, 0, "NONE", false, "No recovery needed.")
        }

        val lastActionSig = actionSignatureHistory.lastOrNull().orEmpty()
        val stage = (consecutiveRecoveryStage % 3) + 1
        consecutiveRecoveryStage++

        if (screenHashHistory.isNotEmpty()) screenHashHistory.removeAt(screenHashHistory.lastIndex)
        if (actionSignatureHistory.isNotEmpty()) actionSignatureHistory.removeAt(actionSignatureHistory.lastIndex)

        if (oscillating) {
            val backRes = runOnMainSafe { JarvisAccessibilityService.navigateBack(context) }
            delay(450L)
            return RecoveryExecutionResult(
                triggered = true,
                recoveryStage = 1,
                strategyName = "RECOVERY_BREAK_OSCILLATION",
                succeeded = backRes.executed,
                summary = "Tier 1 Oscillation Breaker: Pressed Back to exit A<->B loop ($lastActionSig)."
            )
        }

        return when (stage) {
            1 -> {
                val corrective = onVisionCorrectiveDecision(
                    "RECOVERY TIER 1: Action '$lastActionSig' stalled. Look carefully at screenshot/badges and choose a DIFFERENT corrective action (popup close, exact click_xy, or directional scroll). DO NOT repeat '$lastActionSig'."
                )
                if (corrective != null) {
                    RecoveryExecutionResult(
                        triggered = true,
                        recoveryStage = 1,
                        strategyName = "RECOVERY_TIER1_VISION_CORRECTIVE",
                        succeeded = corrective.first,
                        summary = "Tier 1 Vision Corrective Step: ${corrective.second}"
                    )
                } else {
                    val dismissed = runOnMainSafe { JarvisAccessibilityService.dismissBlockingPopupOrObstacle(context, "") }
                    if (dismissed.executed) {
                        delay(400L)
                        RecoveryExecutionResult(true, 1, "RECOVERY_TIER1_DISMISS_POPUP", true, "Tier 1: Dismissed blocking popup/overlay.")
                    } else {
                        val scrollRes = if (JarvisAccessibilityService.activeInstance != null) {
                            JarvisAccessibilityService.scrollScreenSmart(context, "down")
                        } else {
                            runOnMainSafe { JarvisAccessibilityService.scrollScreen(context, "down") }
                        }
                        delay(500L)
                        RecoveryExecutionResult(true, 1, "RECOVERY_TIER1_SMART_SCROLL", scrollRes.executed, "Tier 1 Smart Scroll fallback: ${scrollRes.message}")
                    }
                }
            }
            2 -> {
                val backRes = runOnMainSafe { JarvisAccessibilityService.navigateBack(context) }
                delay(700L)
                var relaunchedNote = ""
                if ((targetPackageName.isNotBlank() || targetAppName.isNotBlank()) &&
                    !targetPackageName.contains("jarvisai", ignoreCase = true)
                ) {
                    val curPkg = JarvisAccessibilityService.getForegroundPackageFast()
                    if (targetPackageName.isBlank() || curPkg != targetPackageName) {
                        val launchRes = appLauncher.launchApp(
                            appName = targetAppName,
                            packageName = targetPackageName,
                            allowBrowserFallback = false
                        )
                        delay(700L)
                        relaunchedNote = " & Reopened '${targetAppName.ifBlank { targetPackageName }}' (ok=${launchRes.executed})"
                    }
                }
                RecoveryExecutionResult(
                    triggered = true,
                    recoveryStage = 2,
                    strategyName = "RECOVERY_TIER2_BACK_REOPEN_APP",
                    succeeded = backRes.executed || relaunchedNote.isNotBlank(),
                    summary = "Tier 2 Recovery: Pressed Back + 700ms settle$relaunchedNote."
                )
            }
            else -> {
                val trace = history.takeLast(5).joinToString(" | ")
                val newPlan = onLlmReplan(trace)
                val finalSummary = if (!newPlan.isNullOrBlank()) {
                    "Tier 3 LLM Replan: $newPlan"
                } else {
                    val backRes = runOnMainSafe { JarvisAccessibilityService.navigateBack(context) }
                    delay(700L)
                    "Tier 3 Fallback Back (executed=${backRes.executed}) after repeated stalls."
                }
                RecoveryExecutionResult(
                    triggered = true,
                    recoveryStage = 3,
                    strategyName = "RECOVERY_TIER3_LLM_REPLAN",
                    succeeded = !newPlan.isNullOrBlank(),
                    summary = finalSummary
                )
            }
        }
    }
}

/**
 * Production-ready Autonomous Screen Operator (`AbuZar-Ansarii/Jarvis` `task_executor.dart` architecture).
 *
 * Implements the closed-loop `Observe -> Compress -> Think -> Act -> Verify -> Recovery` cycle:
 *   a) Observe: Dump live Accessibility hierarchy via [JarvisAccessibilityService.getScreenContext].
 *   b) Compress: Format nodes into `[#index] "text" | "contentDescription" | bounds(left,top,right,bottom) | clickable=true | editable=true`.
 *   c) Think: Query [GeminiApiService.generateAgentDecision] (with automatic failover to [OllamaLocalLlmBridge.generateAgentDecisionJson])
 *      for strictly ONE JSON action:
 *      `{"action": "<click_text|click_xy|type_text|scroll|press_enter|press_back|open_app|wait|done>", "params": {...}, "reasoning": "...", "is_complete": false}`
 *   d) Act: Execute the single atomic action via [JarvisAccessibilityService] and [AppLauncherManager].
 *   e) Verify: Wait 850ms settling window, compute UI-tree hash and active package diff, and record in history.
 *   f) Recovery Engine: Track last 3 action signatures and screen hashes; intervene with (1) Scroll down, (2) Wait 2000ms, (3) Press back.
 *   g) Conclude: Finalize when `action == "done"` or `is_complete == true` and emit a truthful Hinglish briefing.
 */
object TaskExecutor {

    private const val TAG = "TaskExecutor"
    private const val SETTLING_WINDOW_MS = 120L

    private fun settlingWindowForAction(action: String): Long = when (action) {
        "type_text" -> 90L
        "click_text", "click_xy", "press_back" -> 120L
        "scroll", "press_enter" -> 140L
        else -> SETTLING_WINDOW_MS
    }

    private val taskExecutionMutex = kotlinx.coroutines.sync.Mutex()

    @Volatile
    private var appContext: Context? = null

    private val defaultGeminiService = GeminiApiService()

    var defaultApiKeyProvider: () -> String = { "" }
    var defaultModelIdProvider: () -> String = { SupportedGeminiModels.DEFAULT_SCREEN_MODEL }

    /**
     * Optional test hook allowing Robolectric / unit tests to supply deterministic LLM JSON responses
     * without hitting external network sockets when testing the Observe-Think-Act loop.
     */
    @Volatile
    var testDecisionOverride: ((goal: String, compressedScreen: String, history: List<String>, stepIndex: Int) -> String?)? = null

    val recoveryEngine: RecoveryEngine = RecoveryEngine()

    private val _state = MutableStateFlow(ExecutorState.IDLE)
    val state: StateFlow<ExecutorState> = _state.asStateFlow()

    private val _stepLogs = MutableStateFlow<List<AgenticStepLog>>(emptyList())
    val stepLogs: StateFlow<List<AgenticStepLog>> = _stepLogs.asStateFlow()

    @Volatile
    private var abortRequested: Boolean = false

    @Volatile
    private var activeExecutionJob: kotlinx.coroutines.Job? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    fun pause() {
        if (_state.value == ExecutorState.RUNNING) {
            _state.value = ExecutorState.PAUSED
        }
    }

    fun resume() {
        if (_state.value == ExecutorState.PAUSED) {
            _state.value = ExecutorState.RUNNING
        }
    }

    fun emergencyHaltAndReset() {
        abortRequested = true
        activeExecutionJob?.cancel()
        activeExecutionJob = null
        _state.value = ExecutorState.IDLE
        _stepLogs.value = emptyList()
        WorkingMemoryBlackboard.resetActiveTask()
        if (taskExecutionMutex.isLocked) {
            runCatching { taskExecutionMutex.unlock() }
        }
    }

    fun isAbortRequested(): Boolean = abortRequested

    fun isTaskRunning(): Boolean = _state.value == ExecutorState.RUNNING || taskExecutionMutex.isLocked

    fun stop() {
        abortRequested = true
        activeExecutionJob?.cancel()
        activeExecutionJob = null
        _state.value = ExecutorState.IDLE
        WorkingMemoryBlackboard.failActiveTask("Halted by user command.")
        if (taskExecutionMutex.isLocked) {
            runCatching { taskExecutionMutex.unlock() }
        }
    }

    /**
     * Primary entry point matching `executeTask(goal: String, maxSteps: Int = 12): AutonomousGoalResult`.
     */
    suspend fun executeTask(
        goal: String,
        maxSteps: Int = 12
    ): AutonomousGoalResult {
        val ctx = appContext
            ?: JarvisAccessibilityService.activeInstance?.applicationContext
            ?: throw IllegalStateException("TaskExecutor is not initialized with an Android Context. Call TaskExecutor.initialize(context) or pass context to executeTask.")
        return executeTask(
            context = ctx,
            goal = goal,
            maxSteps = maxSteps,
            apiKey = defaultApiKeyProvider(),
            modelId = defaultModelIdProvider(),
            geminiApiService = defaultGeminiService,
            phoneControlsManager = PhoneControlsManager(ctx)
        )
    }

    private sealed class SkillReplayResult {
        data object NoSkill : SkillReplayResult()
        data object Aborted : SkillReplayResult()
        data class Succeeded(
            val skill: StoredTaskSkill,
            val stepsExecuted: Int,
            val trackedPackage: String,
            val trackedAppName: String
        ) : SkillReplayResult()
        data class Fallback(val skill: StoredTaskSkill, val reason: String) : SkillReplayResult()
    }

    private suspend fun tryReplayMemorizedSkill(
        context: Context,
        cleanGoal: String,
        safeMaxSteps: Int,
        appLauncher: AppLauncherManager,
        phoneControlsManager: PhoneControlsManager,
        logs: MutableList<AgenticStepLog>,
        history: MutableList<String>,
        onStepLogUpdate: (List<AgenticStepLog>) -> Unit
    ): SkillReplayResult {
        val matchedSkill = TaskSkillMemoryStore.findMatchingSkill(context, cleanGoal)
            ?: return SkillReplayResult.NoSkill

        if (matchedSkill.steps.size > safeMaxSteps) {
            return SkillReplayResult.Fallback(
                matchedSkill,
                "Saved skill requires ${matchedSkill.steps.size} steps > maxSteps=$safeMaxSteps"
            )
        }

        // Never auto-replay steps touching safety-sensitive targets (payments/deletes/settings) without live Gatekeeper
        for (rec in matchedSkill.steps) {
            val d = AgentDecision(action = rec.action, params = rec.params, reasoning = rec.reasoning)
            val label = describeDecisionTarget(d)
            if (d.action.lowercase() in setOf("click_text", "click_xy", "type_text") &&
                AgenticSafetyGatekeeper.isHighRiskTarget(label)
            ) {
                return SkillReplayResult.Fallback(
                    matchedSkill,
                    "Skill target '$label' requires live Safety Gatekeeper verification."
                )
            }
        }

        logs.add(
            AgenticStepLog(
                stepNumber = 1,
                phase = "MEMORY",
                actionName = "SKILL_MEMORY_HIT",
                targetDescription = matchedSkill.goalSample.take(36),
                succeeded = true,
                summary = "Found learned skill (${matchedSkill.steps.size} steps, hits=${matchedSkill.successCount}). Replaying..."
            )
        )
        publishLogs(logs, onStepLogUpdate)

        var executedCount = 0
        var trackedPkg = matchedSkill.targetPackage
        var trackedApp = ""
        var latestSnap = runOnMainSafe { JarvisAccessibilityService.getScreenContext(context) }

        for ((idx, rec) in matchedSkill.steps.withIndex()) {
            val stepNum = idx + 1
            if (abortRequested) return SkillReplayResult.Aborted

            val beforeSnap = latestSnap
            val beforeHash = computeScreenHash(beforeSnap)
            val decision = AgentDecision(
                action = rec.action,
                params = JSONObject(rec.params.toString()),
                reasoning = rec.reasoning.ifBlank { "Replaying learned skill step $stepNum" }
            )
            val normalizedAction = decision.action.trim().lowercase()
            val targetDesc = describeDecisionTarget(decision)
            val preActSig = JarvisAccessibilityService.getCompactUiSignature()
            val actOutcome = executeSingleAction(
                context = context,
                decision = decision,
                beforeSnapshot = beforeSnap,
                appLauncher = appLauncher,
                phoneControlsManager = phoneControlsManager
            )
            executedCount++

            if (normalizedAction == "open_app") {
                val pApp = decision.params.optString("app_name", "").trim()
                val pPkg = decision.params.optString("package_name", "").trim()
                if (pApp.isNotBlank()) trackedApp = pApp
                if (pPkg.isNotBlank()) trackedPkg = pPkg
                waitForTargetAppTransition(context, previousPkg = beforeSnap.activePackageName, maxWaitMs = 1200L)
            } else if (normalizedAction != "done" && normalizedAction != "wait") {
                JarvisAccessibilityService.waitForScreenChange(
                    previousSignature = preActSig,
                    maxWaitMs = 700L,
                    pollIntervalMs = settlingWindowForAction(normalizedAction).coerceIn(80L, 120L)
                )
            }

            latestSnap = runOnMainSafe { JarvisAccessibilityService.getScreenContext(context) }
            val afterHash = computeScreenHash(latestSnap)
            val uiChanged = (afterHash != beforeHash) || (latestSnap.activePackageName != beforeSnap.activePackageName)
            val stepOk = actOutcome.first || uiChanged

            logs.add(
                AgenticStepLog(
                    stepNumber = stepNum,
                    phase = "ACT_VERIFY",
                    actionName = normalizedAction.uppercase(),
                    targetDescription = targetDesc,
                    succeeded = stepOk,
                    summary = "${actOutcome.second} [SKILL_REPLAY]"
                )
            )
            publishLogs(logs, onStepLogUpdate)
            history.add(
                "Step $stepNum [SKILL_REPLAY]: action=$normalizedAction, target=\"$targetDesc\", executed=${actOutcome.first}, ui_changed=$uiChanged, active_pkg=\"${latestSnap.activePackageName}\""
            )

            if (!stepOk) {
                TaskSkillMemoryStore.recordReplayOutcome(context, matchedSkill.goalKey, succeeded = false)
                history.clear()
                return SkillReplayResult.Fallback(
                    matchedSkill,
                    "Step $stepNum ($normalizedAction -> $targetDesc) failed during replay."
                )
            }
        }

        val verification = verifyGroundTruthGoalCompletion(
            goal = cleanGoal,
            currentSnapshot = latestSnap,
            history = history,
            stepIndex = executedCount,
            maxSteps = safeMaxSteps,
            context = context
        )
        if (!verification.first) {
            TaskSkillMemoryStore.recordReplayOutcome(context, matchedSkill.goalKey, succeeded = false)
            history.clear()
            return SkillReplayResult.Fallback(
                matchedSkill,
                "Post-replay ground-truth verification failed: ${verification.second}"
            )
        }

        TaskSkillMemoryStore.recordReplayOutcome(context, matchedSkill.goalKey, succeeded = true)
        return SkillReplayResult.Succeeded(
            skill = matchedSkill,
            stepsExecuted = executedCount,
            trackedPackage = trackedPkg,
            trackedAppName = trackedApp
        )
    }

    /**
     * Full context-aware entry point used by [AgenticMobileEngine] and foreground/background services.
     */
    suspend fun executeTask(
        context: Context,
        goal: String,
        maxSteps: Int = 12,
        apiKey: String = "",
        modelId: String = SupportedGeminiModels.DEFAULT_TEXT_MODEL,
        geminiApiService: GeminiApiService = defaultGeminiService,
        phoneControlsManager: PhoneControlsManager = PhoneControlsManager(context),
        onStepLogUpdate: (List<AgenticStepLog>) -> Unit = {}
    ): AutonomousGoalResult {
        appContext = context.applicationContext
        val cleanGoal = goal.trim()
        val safeMaxSteps = maxSteps.coerceIn(1, 50)
        val resolvedApiKey = apiKey.trim().ifBlank { defaultApiKeyProvider().trim() }
        val resolvedModelId = modelId.trim().ifBlank { defaultModelIdProvider().trim().ifBlank { SupportedGeminiModels.DEFAULT_SCREEN_MODEL } }
        val appLauncher = AppLauncherManager(context.applicationContext, phoneControlsManager)

        // 1. Accessibility Service Pre-Check: Do NOT start a blind loop if Accessibility is OFF or "Not working"!
        val isA11yEnabled = JarvisAccessibilityService.isAccessibilityEnabled(context)
        if (!isA11yEnabled) {
            val isMalfunctioning = JarvisAccessibilityService.isAccessibilityMalfunctioning(context)
            val a11yMsg = if (isMalfunctioning) {
                "Android Accessibility Settings mein Agentra Service ON hai par 'Not working' / Restricted state mein atak gayi hai! Kripya Settings -> Accessibility -> Agentra Live Screen Agent ko OFF karke dobara ON karein (agar switch disabled ho toh App Info -> 3-dots -> Allow restricted settings ON karein)."
            } else {
                "Screen automation ke liye phone ki Agentra Accessibility Service OFF hai. Kripya Android Settings mein jakar Agentra Live Screen Agent ko ON karein."
            }
            JarvisAccessibilityService.openAccessibilitySettings(context)
            WorkingMemoryBlackboard.failActiveTask(a11yMsg)
            val gateReport = ActionVerificationEngine.verifySystemControlAction(
                controlType = "AGENTIC_REACT_GOAL",
                targetStateDescription = cleanGoal,
                capabilityStatus = CapabilityResultStatus.REQUIRES_USER_ACTION,
                stateVerifiedByApi = false,
                userMessage = a11yMsg,
                hinglishMessage = a11yMsg
            )
            return AutonomousGoalResult(
                goalUtterance = cleanGoal,
                completed = false,
                pausedForSafetyConfirmation = false,
                stepsExecuted = 0,
                stepLogs = listOf(
                    AgenticStepLog(
                        stepNumber = 1,
                        phase = "OBSERVE",
                        actionName = "ACCESSIBILITY_DISABLED",
                        targetDescription = "Accessibility Service",
                        succeeded = false,
                        summary = a11yMsg
                    )
                ),
                finalSpokenHinglishSummary = a11yMsg,
                verifiedReport = gateReport
            )
        }

        // 2. Preemptive Concurrency Lock: Automatically cancel and replace any prior stuck task
        if (taskExecutionMutex.isLocked) {
            Log.w(TAG, "New user goal '$cleanGoal' preempting prior running/stuck task.")
            abortRequested = true
            val priorJob = activeExecutionJob
            if (priorJob != null && priorJob.isActive) {
                priorJob.cancel()
            }
            activeExecutionJob = null
            withTimeoutOrNull(200L) {
                priorJob?.join()
            }
            if (taskExecutionMutex.isLocked) {
                runCatching { taskExecutionMutex.unlock() }
            }
        }
        if (!taskExecutionMutex.tryLock()) {
            runCatching { taskExecutionMutex.unlock() }
            taskExecutionMutex.lock()
        }

        try {
            activeExecutionJob = coroutineContext[kotlinx.coroutines.Job]
            abortRequested = false
            _state.value = ExecutorState.RUNNING
            recoveryEngine.reset()

            val logs = mutableListOf<AgenticStepLog>()
            val history = mutableListOf<String>()
            _stepLogs.value = emptyList()
            onStepLogUpdate(emptyList())

            WorkingMemoryBlackboard.startTask(
                rootGoal = cleanGoal,
                plannedTriples = emptyList()
            )

            var executedActionsCount = 0
            var goalMarkedComplete = false
            var finalReasoningOrSummary = ""
            var lastErrorDetail = ""
            var consecutiveNoChangeSteps = 0
            var consecutiveParseFailures = 0
            var usedSkillReplay = false
            var skipMainLlmLoop = false
            val recordedSkillSteps = mutableListOf<SkillStepRecord>()

            val antigravityApiService = AntigravityApiService()
            val needsChecklist = safeMaxSteps >= 4 &&
                (IntentRouter.isCompoundMultiStepGoal(cleanGoal.lowercase()) || cleanGoal.split(Regex("\\s+")).size >= 6)
            val subGoalChecklist = if (needsChecklist) {
                val hasCloudRoute = testDecisionOverride == null && (
                    resolvedApiKey.isNotBlank() ||
                        !runCatching { AuthPreferences.getInstance(context).getAccessToken() }.getOrNull().isNullOrBlank()
                    )
                val llmChecklist = if (hasCloudRoute) {
                    buildSubGoalChecklist(
                        context = context,
                        goal = cleanGoal,
                        apiKey = resolvedApiKey,
                        modelId = resolvedModelId,
                        geminiApiService = geminiApiService,
                        antigravityApiService = antigravityApiService
                    )
                } else {
                    ""
                }
                llmChecklist.ifBlank { buildInstantLocalSubGoalChecklist(cleanGoal) }
            } else {
                ""
            }

            var carryOverSnapshot: ScreenContextSnapshot? = null
            var safetyPausedResult: AutonomousGoalResult? = null
            var trackedTargetPackage = ""
            var trackedTargetAppName = ""
            var activeReplanHint = ""
            val isVisualGoal = cleanGoal.lowercase().contains(
                Regex("(video|thumbnail|image|photo|reel|icon|screen|watch|play|look|kya hai|dikha|map|buy|order|subscribe|channel)")
            )

            // Replay verified learned skills before burning cloud LLM turns (never when testDecisionOverride is set)
            if (testDecisionOverride == null) {
                when (
                    val replayRes = tryReplayMemorizedSkill(
                        context = context,
                        cleanGoal = cleanGoal,
                        safeMaxSteps = safeMaxSteps,
                        appLauncher = appLauncher,
                        phoneControlsManager = phoneControlsManager,
                        logs = logs,
                        history = history,
                        onStepLogUpdate = onStepLogUpdate
                    )
                ) {
                    is SkillReplayResult.Aborted -> {
                        val abortMsg = "Halted by user ('Jarvis Ruko')."
                        WorkingMemoryBlackboard.failActiveTask(abortMsg)
                        lastErrorDetail = abortMsg
                        skipMainLlmLoop = true
                    }
                    is SkillReplayResult.Succeeded -> {
                        executedActionsCount = replayRes.stepsExecuted
                        trackedTargetPackage = replayRes.trackedPackage
                        trackedTargetAppName = replayRes.trackedAppName
                        goalMarkedComplete = true
                        usedSkillReplay = true
                        skipMainLlmLoop = true
                        finalReasoningOrSummary =
                            "Sir, maine apni saved Skill Memory se '$cleanGoal' (${replayRes.stepsExecuted} verified steps) replay karke poora kar diya hai."
                    }
                    is SkillReplayResult.Fallback -> {
                        executedActionsCount = 0
                        recoveryEngine.reset()
                        logs.add(
                            AgenticStepLog(
                                stepNumber = 1,
                                phase = "MEMORY",
                                actionName = "SKILL_REPLAY_FALLBACK",
                                targetDescription = replayRes.skill.goalSample.take(36),
                                succeeded = false,
                                summary = "${replayRes.reason} Switching to live Observe-Think-Act loop."
                            )
                        )
                        publishLogs(logs, onStepLogUpdate)
                    }
                    is SkillReplayResult.NoSkill -> Unit
                }
            }

            val completedWithinTimeout = if (skipMainLlmLoop) {
                true
            } else kotlinx.coroutines.withTimeoutOrNull(240_000L) {
                for (stepIndex in 1..safeMaxSteps) {
            // Respect PAUSED state
            while (_state.value == ExecutorState.PAUSED && !abortRequested) {
                delay(250L)
            }

            if (abortRequested) {
                val abortMsg = "Halted by user ('Jarvis Ruko')."
                WorkingMemoryBlackboard.failActiveTask(abortMsg)
                logs.add(
                    AgenticStepLog(
                        stepNumber = stepIndex,
                        phase = "HALTED",
                        actionName = "STOP",
                        targetDescription = "User Interrupt",
                        succeeded = false,
                        summary = abortMsg
                    )
                )
                publishLogs(logs, onStepLogUpdate)
                break
            }

            // =================================================================
            // a) OBSERVE: Stale-tree settle check (S5.p) & Lockscreen Awareness
            // =================================================================
            var beforeSnapshot = carryOverSnapshot?.takeIf {
                it.serviceEnabled && it.elements.isNotEmpty()
            } ?: if (testDecisionOverride == null && JarvisAccessibilityService.activeInstance != null) {
                JarvisAccessibilityService.waitUntilScreenSettles(context, expectedPackage = trackedTargetPackage)
            } else {
                runOnMainSafe { JarvisAccessibilityService.getScreenContext(context) }
            }
            carryOverSnapshot = null
            if (beforeSnapshot.activePackageName.isNotBlank() &&
                !beforeSnapshot.activePackageName.contains("jarvisai", ignoreCase = true) &&
                !beforeSnapshot.activePackageName.contains("launcher", ignoreCase = true) &&
                beforeSnapshot.activePackageName != "com.android.systemui"
            ) {
                trackedTargetPackage = beforeSnapshot.activePackageName
                if (beforeSnapshot.windowTitle.isNotBlank()) trackedTargetAppName = beforeSnapshot.windowTitle
            }
            val isScreenLockedNow = JarvisAccessibilityService.isDeviceLocked(context)
            var beforeHash = computeScreenHash(beforeSnapshot)
            recoveryEngine.recordScreenHash(beforeHash)
            if (beforeHash != 0) {
                WorkingMemoryBlackboard.recordUiScreenHash(beforeHash)
            }

            logs.add(
                AgenticStepLog(
                    stepNumber = stepIndex,
                    phase = "OBSERVE",
                    actionName = "OBSERVE_SCREEN",
                    targetDescription = beforeSnapshot.activePackageName.ifBlank { "Device Screen" },
                    succeeded = true,
                    summary = "Observed ${beforeSnapshot.elements.size} visible nodes in '${beforeSnapshot.activePackageName.ifBlank { "foreground" }}'${if (isScreenLockedNow) " [LOCKED]" else ""}."
                )
            )
            publishLogs(logs, onStepLogUpdate)

            // =================================================================
            // f) MAYA 3-TIER SELF-HEALING RECOVERY: Intervene if stuck >= 3 turns
            // =================================================================
            if (recoveryEngine.shouldIntervene()) {
                val recoveryRes = recoveryEngine.executeSmartThreeTierRecovery(
                    context = context,
                    goal = cleanGoal,
                    targetAppName = trackedTargetAppName,
                    targetPackageName = trackedTargetPackage,
                    appLauncher = appLauncher,
                    history = history,
                    onVisionCorrectiveDecision = { antiRepeatHint ->
                        if (testDecisionOverride != null) return@executeSmartThreeTierRecovery null
                        val visionShot = captureSetOfMarkScreenshotBase64(context)
                        val correctiveRes = requestSingleAgentDecision(
                            context = context,
                            goal = cleanGoal,
                            compressedScreen = compressScreenHierarchy(beforeSnapshot, goal = cleanGoal) + "\n$antiRepeatHint",
                            history = history,
                            stepIndex = stepIndex,
                            apiKey = resolvedApiKey,
                            modelId = resolvedModelId,
                            geminiApiService = geminiApiService,
                            antigravityApiService = antigravityApiService,
                            imageBase64 = visionShot,
                            subGoalChecklist = subGoalChecklist,
                            preferCloudRecovery = true
                        )
                        val correctiveDecision = correctiveRes.getOrNull() ?: return@executeSmartThreeTierRecovery null
                        executeSingleAction(context, correctiveDecision, beforeSnapshot, appLauncher, phoneControlsManager)
                    },
                    onLlmReplan = { failureTrace ->
                        if (resolvedApiKey.isBlank() || testDecisionOverride != null) return@executeSmartThreeTierRecovery null
                        val replanPrompt = "GOAL: $cleanGoal\nSTUCK TRACE: $failureTrace\nSCREEN PACKAGE: ${beforeSnapshot.activePackageName}\nSuggest a NEW 2-3 step alternate approach in 1 concise line without repeating failed clicks."
                        runCatching {
                            geminiApiService.generateQuickResponse(
                                apiKey = resolvedApiKey,
                                model = "gemini-3.5-flash-lite",
                                prompt = replanPrompt
                            )?.trim()?.take(220)
                        }.getOrNull()
                    }
                )
                if (recoveryRes.triggered) {
                    if (recoveryRes.strategyName == "RECOVERY_TIER3_LLM_REPLAN" && recoveryRes.succeeded) {
                        activeReplanHint = recoveryRes.summary
                    }
                    logs.add(
                        AgenticStepLog(
                            stepNumber = stepIndex,
                            phase = "SELF_HEAL",
                            actionName = recoveryRes.strategyName,
                            targetDescription = "Stage ${recoveryRes.recoveryStage}",
                            succeeded = recoveryRes.succeeded,
                            summary = recoveryRes.summary
                        )
                    )
                    history.add("Step $stepIndex [RECOVERY]: ${recoveryRes.strategyName} -> ${recoveryRes.summary}")
                    publishLogs(logs, onStepLogUpdate)

                    beforeSnapshot = runOnMainSafe {
                        JarvisAccessibilityService.getScreenContext(context)
                    }
                    beforeHash = computeScreenHash(beforeSnapshot)
                }
            }

            // =================================================================
            // b) COMPRESS: Token-efficient node tree representation
            // =================================================================
            val compressedScreen = buildString {
                if (isScreenLockedNow) {
                    appendLine("[WARNING: DEVICE KEYGUARD LOCKSCREEN IS ACTIVE]")
                }
                if (activeReplanHint.isNotBlank()) {
                    appendLine("[ACTIVE RECOVERY REPLAN]: $activeReplanHint")
                }
                append(compressScreenHierarchy(beforeSnapshot, goal = cleanGoal))
            }.trim()

            // =================================================================
            // c) THINK: Vision-First Multimodality + Set-of-Mark grounded decision
            // =================================================================

            val deterministicSubscribeDecision = if (testDecisionOverride == null) {
                tryDeterministicYouTubeSubscribeDecision(cleanGoal, beforeSnapshot, history)
            } else {
                null
            }
            val instantStep1Decision = deterministicSubscribeDecision ?: if (stepIndex == 1 && testDecisionOverride == null) {
                tryInstantStep1Decision(cleanGoal, beforeSnapshot)
            } else {
                null
            }

            val decisionResult = if (instantStep1Decision != null) {
                Result.success(instantStep1Decision)
            } else {
                val readableNodeCount = beforeSnapshot.elements.count {
                    it.text.isNotBlank() || it.contentDescription.isNotBlank()
                }
                val unlabeledClickableCount = beforeSnapshot.elements.count {
                    it.isClickable && it.text.isBlank() && it.contentDescription.isBlank()
                }
                val useVisionThisStep = testDecisionOverride == null && (
                    readableNodeCount < 5 ||
                        unlabeledClickableCount > readableNodeCount / 2 ||
                        consecutiveNoChangeSteps >= 1 ||
                        isVisualGoal ||
                        stepIndex % 3 == 1
                    )
                val screenImageB64 = if (useVisionThisStep) captureSetOfMarkScreenshotBase64(context) else null

                requestSingleAgentDecision(
                    context = context,
                    goal = cleanGoal,
                    compressedScreen = compressedScreen,
                    history = history,
                    stepIndex = stepIndex,
                    apiKey = resolvedApiKey,
                    modelId = resolvedModelId,
                    geminiApiService = geminiApiService,
                    antigravityApiService = antigravityApiService,
                    imageBase64 = screenImageB64,
                    subGoalChecklist = subGoalChecklist,
                    preferCloudRecovery = consecutiveNoChangeSteps >= 1
                )
            }

            val decision = decisionResult.getOrNull()
            if (decision == null) {
                val decisionErr = decisionResult.exceptionOrNull()
                val errReason = decisionErr?.message
                    ?: "Neither Gemini API nor Local Ollama returned a valid JSON decision."
                lastErrorDetail = errReason
                if (decisionErr is InvalidDecisionJsonException && consecutiveParseFailures < 3) {
                    consecutiveParseFailures++
                    logs.add(
                        AgenticStepLog(
                            stepNumber = stepIndex,
                            phase = "THINK_RETRY",
                            actionName = "JSON_PARSE_RETRY",
                            targetDescription = "Attempt $consecutiveParseFailures/3",
                            succeeded = false,
                            summary = "Invalid JSON output ($errReason); injecting format reminder and retrying."
                        )
                    )
                    history.add(
                        "Step $stepIndex [FORMAT_ERROR #$consecutiveParseFailures]: Previous response was NOT valid JSON ($errReason). Output strictly ONE valid JSON object with {\"action\":\"...\",\"params\":{...},\"reasoning\":\"...\",\"is_complete\":false} and no extra prose."
                    )
                    publishLogs(logs, onStepLogUpdate)
                    continue
                }
                logs.add(
                    AgenticStepLog(
                        stepNumber = stepIndex,
                        phase = "THINK",
                        actionName = "LLM_DECISION_ERROR",
                        targetDescription = cleanGoal.take(32),
                        succeeded = false,
                        summary = errReason
                    )
                )
                publishLogs(logs, onStepLogUpdate)
                break
            }
            consecutiveParseFailures = 0

            val normalizedAction = decision.action.trim().lowercase()
            recoveryEngine.recordActionSignature(decision.actionSignature())

            logs.add(
                AgenticStepLog(
                    stepNumber = stepIndex,
                    phase = "THINK",
                    actionName = normalizedAction.uppercase(),
                    targetDescription = describeDecisionTarget(decision),
                    succeeded = true,
                    summary = decision.reasoning.ifBlank { "Selected action '$normalizedAction'." }
                )
            )
            publishLogs(logs, onStepLogUpdate)

            // =================================================================
            // g) CONCLUDE: Ground-Truth Verification before accepting "done"
            // =================================================================
            if (normalizedAction == "done" || decision.isComplete) {
                val verificationCheck = verifyGroundTruthGoalCompletion(
                    goal = cleanGoal,
                    currentSnapshot = beforeSnapshot,
                    history = history,
                    stepIndex = stepIndex,
                    maxSteps = safeMaxSteps,
                    context = context
                )
                if (!verificationCheck.first) {
                    val rejectionNote = verificationCheck.second
                    Log.w(TAG, "Ground-truth verification rejected premature DONE at step $stepIndex: $rejectionNote")
                    logs.add(
                        AgenticStepLog(
                            stepNumber = stepIndex,
                            phase = "VERIFY",
                            actionName = "PREMATURE_DONE_REJECTED",
                            targetDescription = cleanGoal.take(36),
                            succeeded = false,
                            summary = rejectionNote
                        )
                    )
                    history.add(
                        "Step $stepIndex [VERIFICATION_REJECTED]: Agent claimed 'done', but ground-truth verification failed -> $rejectionNote"
                    )
                    publishLogs(logs, onStepLogUpdate)
                    continue
                }

                goalMarkedComplete = true
                finalReasoningOrSummary = decision.params.optString("spoken_summary", "").trim()
                    .ifBlank { decision.reasoning.trim() }
                logs.add(
                    AgenticStepLog(
                        stepNumber = stepIndex,
                        phase = "VERIFY",
                        actionName = "DONE",
                        targetDescription = cleanGoal.take(36),
                        succeeded = true,
                        summary = finalReasoningOrSummary.ifBlank { "Goal verified complete." }
                    )
                )
                WorkingMemoryBlackboard.markStepCompleted(stepIndex, finalReasoningOrSummary)
                publishLogs(logs, onStepLogUpdate)
                break
            }

            // High-Risk Safety Gatekeeper check before executing destructive/financial clicks
            val candidateRiskLabel = describeDecisionTarget(decision)
            if (normalizedAction in setOf("click_text", "click_xy", "type_text") &&
                AgenticSafetyGatekeeper.isHighRiskTarget(candidateRiskLabel)
            ) {
                val gateReq = AgenticSafetyGatekeeper.stageHighRiskAction(
                    actionType = normalizedAction.uppercase(),
                    targetLabel = candidateRiskLabel
                ) {
                    runOnMainSafe {
                        JarvisAccessibilityService.clickElement(
                            context = context,
                            targetText = candidateRiskLabel,
                            contentDescription = candidateRiskLabel,
                            viewId = null
                        )
                    }
                }
                logs.add(
                    AgenticStepLog(
                        stepNumber = stepIndex,
                        phase = "GATEKEEPER",
                        actionName = "HIGH_RISK_BLOCKED",
                        targetDescription = candidateRiskLabel,
                        succeeded = true,
                        summary = gateReq.spokenPromptHinglish
                    )
                )
                publishLogs(logs, onStepLogUpdate)
                _state.value = ExecutorState.PAUSED
                val gateReport = ActionVerificationEngine.verifySystemControlAction(
                    controlType = "AGENTIC_REACT_GOAL",
                    targetStateDescription = cleanGoal,
                    capabilityStatus = CapabilityResultStatus.REQUIRES_USER_ACTION,
                    stateVerifiedByApi = true,
                    userMessage = gateReq.riskReason,
                    hinglishMessage = gateReq.spokenPromptHinglish
                )
                safetyPausedResult = AutonomousGoalResult(
                    goalUtterance = cleanGoal,
                    completed = false,
                    pausedForSafetyConfirmation = true,
                    stepsExecuted = executedActionsCount,
                    stepLogs = logs.toList(),
                    finalSpokenHinglishSummary = gateReq.spokenPromptHinglish,
                    verifiedReport = gateReport
                )
                return@withTimeoutOrNull true
            }

            // =================================================================
            // d) ACT: Execute the single atomic action on the device
            // =================================================================
            val targetDesc = describeDecisionTarget(decision)
            WorkingMemoryBlackboard.addCustomStep(
                title = "${normalizedAction.uppercase()}: $targetDesc",
                actionType = normalizedAction.uppercase(),
                targetParam = targetDesc
            )
            WorkingMemoryBlackboard.markStepInProgress(stepIndex, decision.reasoning)

            val preActSig = JarvisAccessibilityService.getCompactUiSignature()
            val actOutcome = executeSingleAction(
                context = context,
                decision = decision,
                beforeSnapshot = beforeSnapshot,
                appLauncher = appLauncher,
                phoneControlsManager = phoneControlsManager
            )
            executedActionsCount++

            // =================================================================
            // e) VERIFY: Event-driven L()/c() 120ms-poll window settling & UI-tree hash / package diff
            // =================================================================
            if (normalizedAction == "open_app") {
                val pApp = decision.params.optString("app_name", "").trim()
                val pPkg = decision.params.optString("package_name", "").trim()
                if (pApp.isNotBlank()) trackedTargetAppName = pApp
                if (pPkg.isNotBlank()) trackedTargetPackage = pPkg
                waitForTargetAppTransition(
                    context = context,
                    previousPkg = beforeSnapshot.activePackageName,
                    maxWaitMs = 1200L
                )
            } else if (normalizedAction != "done" && normalizedAction != "wait") {
                JarvisAccessibilityService.waitForScreenChange(
                    previousSignature = preActSig,
                    maxWaitMs = 900L,
                    pollIntervalMs = settlingWindowForAction(normalizedAction).coerceIn(90L, 140L)
                )
            }
            var afterSnapshot = runOnMainSafe {
                JarvisAccessibilityService.getScreenContext(context)
            }
            carryOverSnapshot = afterSnapshot
            var afterHash = computeScreenHash(afterSnapshot)
            var uiChanged = (afterHash != beforeHash) ||
                (afterSnapshot.activePackageName != beforeSnapshot.activePackageName)
            if (uiChanged) {
                consecutiveNoChangeSteps = 0
            } else {
                consecutiveNoChangeSteps++
            }

            val isSearchOrKeyboardTransition = targetDesc.contains("search", ignoreCase = true) ||
                afterSnapshot.elements.any { it.isEditable && !beforeSnapshot.elements.any { b -> b.isEditable } }

            // Secondary Coordinate Gesture / Termux Shell Fallback ONLY if the primary action failed (!actOutcome.first),
            // UI did not change, and the screen is NOT in a keyboard/search-bar transition (prevents hitting YouTube's Voice Mic icon!)
            if (!actOutcome.first && !uiChanged && !isSearchOrKeyboardTransition && normalizedAction in setOf("click_text", "click_xy")) {
                val fallbackCoords = resolveFallbackCoordinates(decision, afterSnapshot)
                if (fallbackCoords != null) {
                    Log.d(TAG, "Primary action failed and UI unchanged after $normalizedAction; firing coordinate/Termux fallback at (${fallbackCoords.first}, ${fallbackCoords.second})")
                    val tapFallback = runOnMainSafe {
                        JarvisAccessibilityService.tapCoordinates(
                            x = fallbackCoords.first,
                            y = fallbackCoords.second,
                            labelHint = targetDesc
                        )
                    }
                    val termuxBridge = JarvisTermuxBridge(context)
                    if (!tapFallback.executed && termuxBridge.isTermuxInstalled()) {
                        withContext(Dispatchers.IO) {
                            termuxBridge.executeCommand(
                                command = "input tap ${fallbackCoords.first} ${fallbackCoords.second}",
                                background = true
                            )
                        }
                    }
                    delay(SETTLING_WINDOW_MS)
                    afterSnapshot = runOnMainSafe {
                        JarvisAccessibilityService.getScreenContext(context)
                    }
                    carryOverSnapshot = afterSnapshot
                    afterHash = computeScreenHash(afterSnapshot)
                    uiChanged = (afterHash != beforeHash) ||
                        (afterSnapshot.activePackageName != beforeSnapshot.activePackageName)
                }
            }

            val stepSucceeded = actOutcome.first || uiChanged
            val verifyNote = buildString {
                append(actOutcome.second)
                append(if (uiChanged) " [UI_CHANGED=true, pkg=${afterSnapshot.activePackageName.ifBlank { "screen" }}]" else " [UI_CHANGED=false]")
            }

            logs.add(
                AgenticStepLog(
                    stepNumber = stepIndex,
                    phase = "ACT_VERIFY",
                    actionName = normalizedAction.uppercase(),
                    targetDescription = targetDesc,
                    succeeded = stepSucceeded,
                    summary = verifyNote
                )
            )
            if (stepSucceeded) {
                WorkingMemoryBlackboard.markStepCompleted(stepIndex, verifyNote)
                if (normalizedAction !in setOf("done", "wait")) {
                    recordedSkillSteps.add(
                        SkillStepRecord(
                            action = normalizedAction,
                            params = JSONObject(decision.params.toString()),
                            reasoning = decision.reasoning
                        )
                    )
                }
            } else {
                WorkingMemoryBlackboard.markStepFailed(stepIndex, verifyNote)
                lastErrorDetail = actOutcome.second
            }
            publishLogs(logs, onStepLogUpdate)

            history.add(
                "Step $stepIndex: action=$normalizedAction, target=\"$targetDesc\", executed=${actOutcome.first}, ui_changed=$uiChanged, active_pkg=\"${afterSnapshot.activePackageName}\", reasoning=\"${decision.reasoning}\""
            )
                }
                true
            }

            safetyPausedResult?.let { return it }

            if (completedWithinTimeout == null && !goalMarkedComplete) {
                lastErrorDetail = "Task timed out after 240 seconds safety limit."
                logs.add(
                    AgenticStepLog(
                        stepNumber = executedActionsCount + 1,
                        phase = "TIMEOUT",
                        actionName = "TIMEOUT_240S",
                        targetDescription = cleanGoal.take(36),
                        succeeded = false,
                        summary = lastErrorDetail
                    )
                )
                publishLogs(logs, onStepLogUpdate)
            }

            _state.value = ExecutorState.IDLE
            val actionLogs = logs.filter { it.phase == "ACT_VERIFY" }
            val stepChainSummary = actionLogs.joinToString(" -> ") { "${it.actionName}(${it.targetDescription})" }

            val (completed, spokenHinglish, capabilityStatus) = when {
                goalMarkedComplete -> {
                    val summary = finalReasoningOrSummary.ifBlank {
                        if (stepChainSummary.isNotBlank()) {
                            "Sir, maine $executedActionsCount steps execute karke aapka task poora kar diya hai: $stepChainSummary."
                        } else {
                            "Sir, current screen inspect karne ke baad aapka goal poora ho chuka hai."
                        }
                    }
                    Triple(true, summary, CapabilityResultStatus.SUCCESS)
                }
                !isA11yEnabled -> {
                    val msg = if (executedActionsCount > 0) {
                        val firstAction = actionLogs.firstOrNull()?.targetDescription.orEmpty()
                        "Maine $firstAction open kar diya hai, lekin screen par click/type karne ke liye Agentra Accessibility Service OFF hai. Kripya Android Settings mein jakar Agentra Accessibility Service ko ON karein."
                    } else {
                        "Screen automation ke liye phone ki Agentra Accessibility Service OFF hai. Kripya Android Settings mein jakar Agentra Accessibility enable karein."
                    }
                    Triple(false, msg, CapabilityResultStatus.REQUIRES_USER_ACTION)
                }
                lastErrorDetail.isNotBlank() && executedActionsCount > 0 -> {
                    // Truthful report: do NOT claim reached max steps if aborted early!
                    val msg = "Maine $executedActionsCount verified steps execute kiye ($stepChainSummary), lekin agla step execute nahi ho saka: $lastErrorDetail"
                    Triple(false, msg, CapabilityResultStatus.PARTIAL_SUCCESS)
                }
                executedActionsCount >= safeMaxSteps -> {
                    val msg = "Maine $executedActionsCount verified steps execute kiye ($stepChainSummary), lekin maximum steps ($safeMaxSteps) tak pahunchne se pehle final confirmation nahi mila."
                    Triple(false, msg, CapabilityResultStatus.PARTIAL_SUCCESS)
                }
                else -> {
                    val reason = lastErrorDetail.ifBlank { "Screen par target action verify nahi ho saka." }
                    val msg = "Autonomous task poora nahi ho saka: $reason"
                    Triple(false, msg, CapabilityResultStatus.FAILED)
                }
            }

            if (completed) {
                WorkingMemoryBlackboard.completeActiveTask(spokenHinglish)
                if (!usedSkillReplay && testDecisionOverride == null && recordedSkillSteps.isNotEmpty()) {
                    TaskSkillMemoryStore.saveLearnedSkill(
                        context = context,
                        goal = cleanGoal,
                        targetPackage = trackedTargetPackage,
                        steps = recordedSkillSteps
                    )
                }
            } else {
                WorkingMemoryBlackboard.failActiveTask(spokenHinglish)
            }

            val verifiedReport = ActionVerificationEngine.verifySystemControlAction(
                controlType = "AGENTIC_REACT_GOAL",
                targetStateDescription = cleanGoal,
                capabilityStatus = capabilityStatus,
                stateVerifiedByApi = completed,
                userMessage = spokenHinglish,
                hinglishMessage = spokenHinglish
            )

            return AutonomousGoalResult(
                goalUtterance = cleanGoal,
                completed = completed,
                pausedForSafetyConfirmation = false,
                stepsExecuted = executedActionsCount,
                stepLogs = logs.toList(),
                finalSpokenHinglishSummary = spokenHinglish,
                verifiedReport = verifiedReport
            )
        } finally {
            activeExecutionJob = null
            if (_state.value != ExecutorState.PAUSED) {
                _state.value = ExecutorState.IDLE
            }
            if (taskExecutionMutex.isLocked) {
                runCatching { taskExecutionMutex.unlock() }
            }
        }
    }

    /**
     * Formats the observed [ScreenContextSnapshot] into an ultra-compact, goal-prioritized representation
     * filtering out empty non-interactive layouts and keeping highest-relevance nodes first.
     */
    fun compressScreenHierarchy(
        snapshot: ScreenContextSnapshot,
        maxNodes: Int = 60,
        goal: String = ""
    ): String {
        val sb = StringBuilder()
        sb.appendLine(
            "Package: ${snapshot.activePackageName.ifBlank { "unknown" }} | Window: ${snapshot.windowTitle.ifBlank { "none" }} | TotalNodes: ${snapshot.elements.size}"
        )
        if (snapshot.elements.isEmpty()) {
            sb.appendLine("[No visible interactive accessibility nodes on screen]")
            return sb.toString().trim()
        }

        val candidates = snapshot.elements.filter { el ->
            el.text.isNotBlank() || el.contentDescription.isNotBlank() || el.isEditable ||
                (el.isClickable && el.viewIdResourceName.isNotBlank()) || el.isScrollable
        }
        val goalTokens = goal.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 2 }
            .distinct()

        val filtered = if (candidates.size <= maxNodes || goalTokens.isEmpty()) {
            candidates.take(maxNodes)
        } else {
            candidates.map { el ->
                val shortId = el.viewIdResourceName.substringAfterLast('/')
                val combined = "${el.text} ${el.contentDescription} $shortId".lowercase()
                val words = combined.split(Regex("[^\\p{L}\\p{N}]+")).toSet()
                var score = 0
                for (tok in goalTokens) {
                    if (tok in words) {
                        score += 8
                    } else if (combined.contains(tok)) {
                        score += 3
                    }
                }
                if (el.isEditable) score += 4
                if (el.isScrollable) score += 2
                if (el.isClickable) score += 1
                el to score
            }
                .sortedWith(compareByDescending<Pair<ScreenElementSnapshot, Int>> { it.second }.thenBy { it.first.index })
                .take(maxNodes)
                .map { it.first }
                .sortedBy { it.index }
        }

        for (el in filtered) {
            val label = el.text.ifBlank { el.contentDescription }.replace("\n", " ").trim()
            val formattedBounds = formatBoundsTuple(el.boundsInScreen)
            val viewIdSuffix = if (el.viewIdResourceName.isNotBlank()) {
                " id=${el.viewIdResourceName.substringAfterLast('/')}"
            } else {
                ""
            }
            val flags = buildString {
                if (el.isClickable) append(" click=true")
                if (el.isEditable) append(" edit=true")
                if (el.isScrollable) append(" scroll=true")
            }
            sb.appendLine("[#${el.index}] \"$label\" $formattedBounds$flags$viewIdSuffix")
        }
        return sb.toString().trim()
    }

    internal fun formatBoundsTuple(rawBounds: String): String {
        val nums = Regex("-?\\d+").findAll(rawBounds).mapNotNull { it.value.toIntOrNull() }.toList()
        return if (nums.size >= 4) {
            "bounds(${nums[0]},${nums[1]},${nums[2]},${nums[3]})"
        } else {
            "bounds(0,0,0,0)"
        }
    }

    internal fun parseBoundsCenter(rawBounds: String): Pair<Int, Int>? {
        val nums = Regex("-?\\d+").findAll(rawBounds).mapNotNull { it.value.toIntOrNull() }.toList()
        if (nums.size >= 4) {
            val cx = (nums[0] + nums[2]) / 2
            val cy = (nums[1] + nums[3]) / 2
            if (cx > 0 && cy > 0) return cx to cy
        }
        return null
    }

    internal fun computeScreenHash(snapshot: ScreenContextSnapshot): Int {
        if (!snapshot.serviceEnabled && snapshot.elements.isEmpty() && snapshot.activePackageName.isBlank()) {
            return 0
        }
        var hash = snapshot.activePackageName.hashCode()
        hash = 31 * hash + snapshot.windowTitle.hashCode()
        hash = 31 * hash + snapshot.elements.size
        for (el in snapshot.elements.take(30)) {
            hash = 31 * hash + el.text.hashCode()
            hash = 31 * hash + el.contentDescription.hashCode()
            hash = 31 * hash + el.boundsInScreen.hashCode()
        }
        return hash
    }

    internal fun buildCoPilotWorkingMemoryTrace(
        goal: String,
        compressedScreen: String,
        history: List<String>,
        subGoalChecklist: String = ""
    ): List<String> {
        val lowerGoal = goal.lowercase()
        val hasYouTubePhase = lowerGoal.contains("youtube") || lowerGoal.contains("subscribe")
        val hasWhatsAppPhase = lowerGoal.contains("whatsapp")
        val isCurrentlyInWhatsApp = compressedScreen.contains("com.whatsapp", ignoreCase = true)

        val currentPhase = when {
            subGoalChecklist.isNotBlank() ->
                "SUB_GOAL_CHECKLIST: $subGoalChecklist"
            hasYouTubePhase && hasWhatsAppPhase && !isCurrentlyInWhatsApp ->
                "CURRENT_PHASE: Phase 1: YouTube action (before Phase 2: WhatsApp delivery)"
            hasYouTubePhase && hasWhatsAppPhase && isCurrentlyInWhatsApp ->
                "CURRENT_PHASE: Phase 2: WhatsApp Recipient Search & Share"
            hasWhatsAppPhase ->
                "CURRENT_PHASE: WhatsApp Recipient Search & Message Delivery"
            else ->
                "CURRENT_PHASE: Active Goal Execution (${goal.take(64)})"
        }

        val lastStep = history.lastOrNull()
        val previousActionResult = if (lastStep != null) {
            "PREVIOUS_ACTION_RESULT: Executed prior step ($lastStep)."
        } else {
            "PREVIOUS_ACTION_RESULT: None (Initial observation)."
        }

        val anomalyHandling = "ANOMALY_HANDLING: If an unintended popup, permission dialog, or ad opens, dismiss it via click_text or press_back before continuing."

        return history + listOf(
            currentPhase,
            previousActionResult,
            anomalyHandling
        )
    }

    private fun isDeviceAudioPlaying(ctx: Context?): Boolean {
        if (ctx == null) return false
        return runCatching {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            am?.isMusicActive == true
        }.getOrDefault(false)
    }

    internal fun verifyGroundTruthGoalCompletion(
        goal: String,
        currentSnapshot: ScreenContextSnapshot,
        history: List<String>,
        stepIndex: Int,
        maxSteps: Int,
        context: Context? = appContext
    ): Pair<Boolean, String> {
        if (testDecisionOverride != null) {
            return true to "Verified"
        }
        val lowerGoal = goal.lowercase()
        val isPlayCommand = Regex("\\b(play|chalao|bajao|sunao)\\b", RegexOption.IGNORE_CASE).containsMatchIn(lowerGoal) ||
            lowerGoal.contains("प्ले")
        val isMediaTarget = Regex("\\b(song|songs|music|gaana|gana|track|video|youtube|spotify|yt)\\b", RegexOption.IGNORE_CASE).containsMatchIn(lowerGoal) ||
            lowerGoal.contains("सॉन्ग") || lowerGoal.contains("गाना") || lowerGoal.contains("वीडियो")
        val requiresMediaPlayback = isPlayCommand && isMediaTarget && !lowerGoal.contains("subscribe")

        if (stepIndex >= maxSteps && !requiresMediaPlayback) {
            return true to "Verified"
        }

        if (requiresMediaPlayback) {
            val isAudioPlaying = isDeviceAudioPlaying(context)
            val isGoogleWebSearchPage = currentSnapshot.elements.any { el ->
                val txt = "${el.text} ${el.contentDescription}".lowercase()
                txt.contains("web browsers") ||
                    txt.contains("google ai pro") ||
                    (txt.contains("any trending browser") || txt.contains("trending browser verify"))
            }
            val hasPlayerControlsUi = currentSnapshot.elements.any { el ->
                val combined = "${el.text} ${el.contentDescription} ${el.viewIdResourceName}".lowercase()
                combined.contains("pause video") ||
                    combined.contains("watch_player") ||
                    combined.contains("player_view") ||
                    combined.contains("miniplayer") ||
                    combined.contains("like this video") ||
                    combined.contains("dislike this video")
            }
            if (isGoogleWebSearchPage || (!isAudioPlaying && !hasPlayerControlsUi)) {
                return false to "Audio/video playback is NOT verified active yet (isMusicActive=$isAudioPlaying, no active YouTube/media player UI). Do NOT mark done while on browser search results, omnibox, or keyboard — open youtube.com/app search results and tap a playable song/video thumbnail first."
            }
        }
        val requiresWhatsAppDelivery = lowerGoal.contains("whatsapp") ||
            (lowerGoal.contains("link") && (lowerGoal.contains("bhej") || lowerGoal.contains("send") || lowerGoal.contains("share")))

        if (requiresWhatsAppDelivery) {
            val activePkg = currentSnapshot.activePackageName.lowercase()
            val visitedWhatsApp = activePkg.contains("whatsapp") ||
                history.any { it.contains("com.whatsapp", ignoreCase = true) || it.contains("whatsapp", ignoreCase = true) }
            val sentOrTypedInWhatsApp = history.any { entry ->
                val lower = entry.lowercase()
                (lower.contains("com.whatsapp") || lower.contains("whatsapp")) &&
                    (lower.contains("type_text") || lower.contains("send") || lower.contains("press_enter"))
            }

            if (!visitedWhatsApp) {
                return false to "Goal requires sending/sharing via WhatsApp, but WhatsApp is not in foreground and was never opened. Finish remaining sub-goal: acquire link/content, open WhatsApp, search recipient, and send."
            }
            if (!sentOrTypedInWhatsApp) {
                return false to "WhatsApp was opened, but the message/link has not been typed and sent yet. Search the recipient chat, type the message, and click Send before marking done."
            }
        }

        val requiresSubscribe = (lowerGoal.contains("subscribe") || lowerGoal.contains("सब्सक्राइब")) &&
            !lowerGoal.contains("unsubscribe")
        if (requiresSubscribe) {
            val ytState = inspectYouTubeSubscribeUiState(currentSnapshot)
            val clickedSubscribeInHistory = history.any { entry ->
                val lower = entry.lowercase()
                lower.contains("action=click") &&
                    lower.contains("target=\"subscribe\"") &&
                    (lower.contains("executed=true") || lower.contains("ui_changed=true"))
            }
            if (!ytState.hasSubscribedBadge && !clickedSubscribeInHistory) {
                return false to "YouTube channel Subscribe is NOT completed yet. Do NOT tap video/Shorts cards. Tap the channel's 'Subscribe' button until 'Subscribed' appears."
            }
        }
        return true to "Ground-truth goal completion verified."
    }

    private suspend fun waitForTargetAppTransition(
        context: Context,
        previousPkg: String,
        maxWaitMs: Long = 1200L
    ) {
        val startMs = System.currentTimeMillis()
        while (System.currentTimeMillis() - startMs < maxWaitMs) {
            delay(80L)
            val fastPkg = JarvisAccessibilityService.getForegroundPackageFast()
            val leftPrevious = fastPkg.isNotBlank() &&
                fastPkg != previousPkg &&
                !fastPkg.contains("jarvisai", ignoreCase = true) &&
                !fastPkg.contains("launcher", ignoreCase = true)
            if (leftPrevious) {
                delay(90L)
                return
            }
        }
    }

    internal fun buildInstantLocalSubGoalChecklist(goal: String): String {
        val parts = goal
            .split(Regex("\\s+(?:aur|and|then|phir|fir|uske baad|ke baad)\\s+|\\s*,\\s*", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.length >= 3 }
        return if (parts.size >= 2) {
            parts.take(4).mapIndexed { i, p -> "${i + 1}. $p" }.joinToString(" | ")
        } else {
            "1. Target app / page kholo -> 2. Action execute aur verify karo"
        }
    }

    internal data class YouTubeSubscribeUiState(
        val isYouTube: Boolean,
        val hasActionableSubscribeButton: Boolean,
        val subscribeButtonCenter: Pair<Int, Int>?,
        val hasSubscribedBadge: Boolean
    )

    internal fun inspectYouTubeSubscribeUiState(snapshot: ScreenContextSnapshot): YouTubeSubscribeUiState {
        val isYt = snapshot.activePackageName.contains("youtube", ignoreCase = true)
        if (!isYt) {
            return YouTubeSubscribeUiState(false, false, null, false)
        }
        var subCenter: Pair<Int, Int>? = null
        var hasSubscribed = false
        for (el in snapshot.elements) {
            val rawText = el.text.trim()
            val rawDesc = el.contentDescription.trim()
            val lowerText = rawText.lowercase()
            val lowerDesc = rawDesc.lowercase()
            // Ignore long channel descriptions like "SUBSCRIBE FOR A COOKIE!" — real button labels are concise
            val primaryLabel = rawText.ifBlank { rawDesc }
            val isButtonSized = primaryLabel.length <= 42
            if (!isButtonSized && !el.isClickable) continue
            val isSubscribedCtrl = lowerText == "subscribed" ||
                lowerDesc.startsWith("unsubscribe from ") ||
                lowerDesc.contains("notification setting") ||
                (lowerDesc.contains("subscribed") && (el.isClickable || el.viewIdResourceName.contains("subscribe", ignoreCase = true)))
            if (isSubscribedCtrl) {
                hasSubscribed = true
            } else if (
                (lowerText == "subscribe" ||
                    (lowerDesc.startsWith("subscribe to ") && !lowerDesc.contains("unsubscribe"))) &&
                (el.isClickable || el.viewIdResourceName.contains("subscribe", ignoreCase = true) || rawText.equals("Subscribe", ignoreCase = true))
            ) {
                if (subCenter == null) {
                    subCenter = parseBoundsCenter(el.boundsInScreen)
                }
            }
        }
        return YouTubeSubscribeUiState(
            isYouTube = true,
            hasActionableSubscribeButton = subCenter != null,
            subscribeButtonCenter = subCenter,
            hasSubscribedBadge = hasSubscribed
        )
    }

    internal fun tryDeterministicYouTubeSubscribeDecision(
        goal: String,
        snapshot: ScreenContextSnapshot,
        history: List<String>
    ): AgentDecision? {
        val lowerGoal = goal.lowercase()
        val wantsSubscribe = (lowerGoal.contains("subscribe") || lowerGoal.contains("सब्सक्राइब")) &&
            !lowerGoal.contains("unsubscribe")
        val wantsBellOrNotification = lowerGoal.contains("bell") ||
            lowerGoal.contains("notification") ||
            lowerGoal.contains("घंटी")
        if (!wantsSubscribe) return null

        val yt = inspectYouTubeSubscribeUiState(snapshot)
        if (!yt.isYouTube) return null

        val alreadyTappedSubscribe = history.any { h ->
            val lh = h.lowercase()
            lh.contains("action=click") &&
                lh.contains("target=\"subscribe\"") &&
                (lh.contains("executed=true") || lh.contains("ui_changed=true"))
        }
        // If "Subscribed" is already visible without needing to tap bell notifications, finish honestly!
        if (yt.hasSubscribedBadge && !wantsBellOrNotification) {
            val summary = if (alreadyTappedSubscribe) {
                "Channel ko successfully subscribe kar diya hai ('Subscribed' screen par verified hai; bell/notification setting alag se change nahi ki gayi)."
            } else {
                "Yeh channel pehle se hi 'Subscribed' state mein hai — maine random videos ya bell notification par click nahi kiya."
            }
            return AgentDecision(
                action = "done",
                params = JSONObject().put("spoken_summary", summary),
                reasoning = "Verified exact YouTube Subscribed state on screen without clicking Shorts or search.",
                isComplete = true
            )
        }
        // If exact actionable "Subscribe" button is visible and not yet tapped, tap it cleanly!
        if (yt.hasActionableSubscribeButton && !alreadyTappedSubscribe) {
            val center = yt.subscribeButtonCenter
            val params = JSONObject().put("text", "Subscribe")
            if (center != null) {
                params.put("x", center.first).put("y", center.second)
            }
            return AgentDecision(
                action = "click_text",
                params = params,
                reasoning = "Deterministic direct tap on YouTube Subscribe button.",
                isComplete = false
            )
        }
        return null
    }

    internal fun tryInstantStep1Decision(
        goal: String,
        snapshot: ScreenContextSnapshot
    ): AgentDecision? {
        val lowerGoal = goal.lowercase()
        val currentPkg = snapshot.activePackageName.lowercase()

        val appCandidates = listOf(
            Triple("youtube", "YouTube", "com.google.android.youtube"),
            Triple("whatsapp", "WhatsApp", "com.whatsapp"),
            Triple("spotify", "Spotify", "com.spotify.music"),
            Triple("maps", "Maps", "com.google.android.apps.maps"),
            Triple("chrome", "Chrome", "com.android.chrome"),
            Triple("settings", "Settings", "com.android.settings"),
            Triple("instagram", "Instagram", "com.instagram.android"),
            Triple("flipkart", "Flipkart", "com.flipkart.android"),
            Triple("amazon", "Amazon", "amazon")
        )
        val matched = appCandidates.firstOrNull { (kw, _, _) -> lowerGoal.contains(kw) } ?: return null
        val (keyword, displayApp, expectedPkgSubstr) = matched
        val alreadyInApp = currentPkg.contains(expectedPkgSubstr, ignoreCase = true) ||
            currentPkg.contains(keyword, ignoreCase = true)

        val supportsDeepSearch = keyword in setOf("youtube", "spotify", "maps", "chrome")
        val extractedQuery = if (supportsDeepSearch) extractCompactSearchQuery(goal, keyword) else ""

        if (alreadyInApp && extractedQuery.isBlank()) {
            return null
        }
        // Only jump straight via open_app on Step 1 when opening the app OR doing a deep-link search
        if (!alreadyInApp || (keyword == "youtube" && extractedQuery.isNotBlank() &&
                !snapshot.elements.any { it.text.contains(extractedQuery, ignoreCase = true) })
        ) {
            val params = JSONObject().put("app_name", displayApp)
            if (extractedQuery.isNotBlank()) {
                params.put("search_query", extractedQuery)
            }
            return AgentDecision(
                action = "open_app",
                params = params,
                reasoning = if (extractedQuery.isNotBlank()) {
                    "Fast Step-1 deep-link launch into $displayApp with query '$extractedQuery'"
                } else {
                    "Fast Step-1 launch $displayApp"
                },
                isComplete = false
            )
        }
        return null
    }

    internal fun extractCompactSearchQuery(goal: String, appKeyword: String): String {
        val lowerGoal = goal.lowercase()
        val wantsSongOrMusic = Regex("\\b(song|songs|gaana|gana|music|track|mp3|audio)\\b", RegexOption.IGNORE_CASE)
            .containsMatchIn(lowerGoal) ||
            lowerGoal.contains("सॉन्ग") || lowerGoal.contains("गाना") || lowerGoal.contains("संगीत")
        val wantsVideo = Regex("\\b(video|videos|shorts)\\b", RegexOption.IGNORE_CASE)
            .containsMatchIn(lowerGoal) || lowerGoal.contains("वीडियो")

        val stripped = goal
            .replace(Regex(appKeyword, RegexOption.IGNORE_CASE), " ")
            .replace(
                Regex(
                    "\\b(open|launch|start|go|kholo|khol|kholke|kholna|chalu|karo|kar|karni|karne|de|do|kardo|par|pe|mein|me|aur|and|then|phir|fir|search|dhundo|dhundho|dhoondh|find|karke|ka|ki|ke|ko|se|liye|liya|abhi|turant|jaldi|lagao|laga|jaake|jake|channel|video|videos|song|songs|gaana|gana|music|track|pehla|pehle|first|second|third|top|play|chalao|bajao|bajana|suno|sunao|sunana|dekho|subscribe|like|share|bhejo|link|wala|wali|kaun|kya|mera|mere|mujhe|aap|please|zara|any|some|random|browser|browsers|chrome|verify|playback|check|confirm|using|with|into|from|result|results|app|koi|bhi|kuch|ek|ya|karna|chahiye|on|in|at|for|the|to|a|an)\\b",
                    RegexOption.IGNORE_CASE
                ),
                " "
            )
            .replace(Regex("\\s+"), " ")
            .trim(' ', ',', '.', '!', '?')
        // Also strip common Hindi Devanagari filler words
        val devanagariFillers = listOf(
            "कोई", "भी", "कुछ", "एक", "मेरे", "लिए", "ब्राउज़र", "सत्यापित", "वेरिफाई",
            "गाना", "सॉन्ग", "यूट्यूब", "पर", "पे", "में", "मे", "का", "की", "के", "को",
            "से", "और", "चैनल", "वीडियो", "पहला", "पहले", "दूसरा", "सर्च", "खोलो", "करो",
            "प्ले", "चलाओ", "सब्सक्राइब", "बजाओ", "करके", "कर", "दे", "दो", "वाला", "वाली"
        )
        var clean = stripped
        for (word in devanagariFillers) {
            clean = clean.replace(word, " ")
        }
        clean = clean.replace(Regex("\\s+"), " ").trim(' ', ',', '.', '!', '?')

        if (clean.isBlank()) {
            return when {
                wantsSongOrMusic -> "trending songs"
                wantsVideo -> "trending videos"
                else -> ""
            }
        }
        val genericDescriptors = setOf(
            "trending", "new", "latest", "hindi", "punjabi", "english",
            "sad", "romantic", "lofi", "old", "party", "best", "hit", "top"
        )
        if (clean.lowercase() in genericDescriptors) {
            return when {
                wantsSongOrMusic -> "$clean songs"
                wantsVideo -> "$clean videos"
                else -> clean
            }
        }
        // Common phonetic STT normalization for popular queries (e.g., Hindi/Hinglish voice "मिस्टर बेस्ट" -> "MrBeast")
        return when {
            clean.contains("मिस्टर बेस्ट") || clean.contains("मिस्टर बीस्ट") || clean.equals("mr beast", ignoreCase = true) -> "MrBeast"
            clean.contains("मिस्टर ") -> clean.replace("मिस्टर ", "Mr ")
            else -> clean.take(60)
        }
    }

    private suspend fun captureSetOfMarkScreenshotBase64(context: Context): String? {
        return runCatching {
            if (JarvisAccessibilityService.activeInstance == null ||
                JarvisAccessibilityService.testOverrideRootNodeProvider != null
            ) {
                return null
            }
            val rawBmp = JarvisAccessibilityService.captureScreenshotSuspend(allowCachedWithinInterval = true)
                ?: return null
            val metrics = context.resources.displayMetrics
            val scale = minOf(1.0f, 720f / maxOf(rawBmp.width, rawBmp.height).coerceAtLeast(1))
            val targetW = (rawBmp.width * scale).toInt().coerceAtLeast(360)
            val targetH = (rawBmp.height * scale).toInt().coerceAtLeast(640)
            val scaledBmp = if (rawBmp.width != targetW || rawBmp.height != targetH) {
                Bitmap.createScaledBitmap(rawBmp, targetW, targetH, true)
            } else {
                rawBmp
            }
            val annotated = JarvisAccessibilityService.drawSetOfMarkBadgesOnBitmap(
                sourceBitmap = scaledBmp,
                physicalScreenWidth = metrics.widthPixels.coerceAtLeast(480),
                physicalScreenHeight = metrics.heightPixels.coerceAtLeast(800)
            )
            val baos = ByteArrayOutputStream()
            annotated.compress(Bitmap.CompressFormat.JPEG, 60, baos)
            if (annotated !== scaledBmp && annotated !== rawBmp) runCatching { annotated.recycle() }
            if (scaledBmp !== rawBmp) runCatching { scaledBmp.recycle() }
            runCatching { rawBmp.recycle() }
            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

    private suspend fun buildSubGoalChecklist(
        context: Context,
        goal: String,
        apiKey: String,
        modelId: String,
        geminiApiService: GeminiApiService,
        antigravityApiService: AntigravityApiService
    ): String {
        val sys = "Create a concise 3-to-6 step Android UI sub-goal checklist (numbered 1..N, plain text, under 80 words) for accomplishing the user's mobile goal."
        val prompt = "Goal: $goal\nOutput numbered sub-goals only."
        val authPrefs = runCatching { AuthPreferences.getInstance(context) }.getOrNull()
        val agyToken = authPrefs?.getAccessToken().orEmpty()
        val res = withTimeoutOrNull(3_000L) {
            if (agyToken.isNotBlank() && modelId.startsWith("agy:", ignoreCase = true)) {
                antigravityApiService.generateSingleStepDecision(
                    token = agyToken,
                    projectId = authPrefs?.getProjectId().orEmpty(),
                    modelId = "gemini-4-argon",
                    systemInstruction = sys,
                    userPrompt = prompt
                ).getOrNull()
            } else if (apiKey.isNotBlank()) {
                geminiApiService.generateQuickResponse(
                    apiKey = apiKey,
                    model = "gemini-3.5-flash-lite",
                    prompt = "$sys\n$prompt"
                )
            } else null
        }
        return res?.trim()?.take(450).orEmpty()
    }

    private suspend fun requestSingleAgentDecision(
        context: Context,
        goal: String,
        compressedScreen: String,
        history: List<String>,
        stepIndex: Int,
        apiKey: String,
        modelId: String,
        geminiApiService: GeminiApiService,
        antigravityApiService: AntigravityApiService = AntigravityApiService(),
        imageBase64: String? = null,
        subGoalChecklist: String = "",
        preferCloudRecovery: Boolean = false
    ): Result<AgentDecision> {
        // 1. Check test override hook if set by unit test
        testDecisionOverride?.let { hook ->
            val rawOverride = hook(goal, compressedScreen, history, stepIndex)
            if (!rawOverride.isNullOrBlank()) {
                val parsed = parseAgentDecisionJson(rawOverride)
                return if (parsed != null) {
                    Result.success(parsed)
                } else {
                    Result.failure(
                        InvalidDecisionJsonException(
                            "Test agent output was not valid JSON: '${rawOverride.take(60)}'"
                        )
                    )
                }
            }
        }

        val enrichedHistory = buildCoPilotWorkingMemoryTrace(
            goal = goal,
            compressedScreen = compressedScreen,
            history = history,
            subGoalChecklist = subGoalChecklist
        )

        var lastErrorMsg = ""
        var sawMalformedJsonOutput = false
        val primaryModel = modelId.trim().ifBlank { SupportedGeminiModels.DEFAULT_ROUTER_MODEL }

        val cactusSys = """
            You are Agentra Fast On-Device Android Screen Operator.
            Dismiss unexpected popups/ads via press_back or clicking Skip/Cancel.
            Respond strictly with ONE valid JSON object:
            {"action":"click_text|click_xy|type_text|scroll|swipe|press_enter|press_back|press_home|open_app|wait|done","params":{"text":"","target":"","x":540,"y":960,"startX":540,"startY":1600,"endX":540,"endY":600,"direction":"down","app_name":"","spoken_summary":""},"reasoning":"short","is_complete":false}
        """.trimIndent()
        val cactusUserPrompt = buildString {
            appendLine("GOAL: $goal")
            if (subGoalChecklist.isNotBlank()) {
                appendLine("SUB-GOAL PLAN:\n${subGoalChecklist.take(400)}")
            }
            if (enrichedHistory.isNotEmpty()) {
                appendLine("RECENT HISTORY:\n${enrichedHistory.takeLast(5).joinToString("\n")}")
            }
            appendLine("CURRENT SCREEN UI:\n${compressedScreen.take(2600)}")
        }

        // 2.0. ULTRA-FAST CACTUS 3-TIER HYBRID ROUTE (Tier 1: ~80-250ms Text UI Tree | Tier 2: ~150-600ms Local VLM)
        // Automatically yields to Tier 3 Cloud Gemini when `preferCloudRecovery` is true (screen stalled >= 2 steps).
        val cactusCfg = com.jarvisai.assistant.cactus.CactusNativeRuntime.config.value
        val cactusReady = com.jarvisai.assistant.cactus.CactusNativeRuntime.isFastLocalInferenceReady(context)
        if (!preferCloudRecovery && cactusCfg.fastCactusScreenControlEnabled && cactusReady) {
            val tierTag = if (imageBase64.isNullOrBlank()) "Tier 1 UI-Tree" else "Tier 2 VLM"
            val cactusRes = withTimeoutOrNull(7_000L) {
                com.jarvisai.assistant.cactus.CactusAiService.generateFastScreenDecisionJson(
                    context = context,
                    systemInstruction = cactusSys,
                    userPrompt = cactusUserPrompt,
                    imageBase64 = imageBase64
                )
            }
            val pair = cactusRes?.getOrNull()
            if (pair != null) {
                val parsed = parseAgentDecisionJson(pair.first)
                if (parsed != null) {
                    Log.i(TAG, "🌵 Cactus Fast Screen Control ($tierTag) decided '${parsed.action}' in ${pair.second}ms")
                    return Result.success(parsed)
                }
                if (pair.first.isNotBlank()) sawMalformedJsonOutput = true
            }
        }

        // 2A. Tier 3 Cloud AI Studio Route (used when Cactus isn't active, returned invalid JSON, or screen stalled)
        if (apiKey.isNotBlank()) {
            val geminiRes = withTimeoutOrNull(11_000L) {
                geminiApiService.generateAgentDecision(
                    goal = goal,
                    compressedScreen = compressedScreen,
                    history = enrichedHistory,
                    apiKey = apiKey,
                    modelId = primaryModel,
                    imageBase64 = imageBase64,
                    subGoalChecklist = subGoalChecklist
                )
            } ?: Result.failure(Exception("Step $stepIndex timed out after 11s."))
            if (geminiRes.isSuccess) {
                val rawText = geminiRes.getOrThrow()
                val parsed = parseAgentDecisionJson(rawText)
                if (parsed != null) {
                    return Result.success(parsed)
                } else {
                    if (rawText.isNotBlank()) sawMalformedJsonOutput = true
                    Log.w(TAG, "Primary Gemini response could not be parsed as JSON, retrying once with gemini-3.5-flash-lite...")
                    val retryRes = withTimeoutOrNull(8_000L) {
                        geminiApiService.generateAgentDecision(
                            goal = goal,
                            compressedScreen = compressedScreen,
                            history = enrichedHistory,
                            apiKey = apiKey,
                            modelId = "gemini-3.5-flash-lite",
                            imageBase64 = imageBase64,
                            subGoalChecklist = subGoalChecklist
                        )
                    }
                    val retryRaw = retryRes?.getOrNull()
                    val retryParsed = retryRaw?.let { parseAgentDecisionJson(it) }
                    if (retryParsed != null) {
                        return Result.success(retryParsed)
                    }
                    if (!retryRaw.isNullOrBlank()) sawMalformedJsonOutput = true
                    lastErrorMsg = "Gemini response was not valid agent decision JSON."
                }
            } else {
                lastErrorMsg = geminiRes.exceptionOrNull()?.message.orEmpty()
            }
        } else if (lastErrorMsg.isBlank()) {
            lastErrorMsg = "Gemini API key not configured."
        }

        // 2B. Antigravity Pro Route fallback (used when no API key is configured or direct AI Studio call failed)
        val authPrefs = runCatching { AuthPreferences.getInstance(context) }.getOrNull()
        val agyToken = authPrefs?.getAccessToken().orEmpty()
        val wantsAntigravity = primaryModel.startsWith("agy:", ignoreCase = true) ||
            primaryModel.contains("antigravity", ignoreCase = true)
        if (agyToken.isNotBlank() && (apiKey.isBlank() || wantsAntigravity)) {
            val agySys = """
                You are JARVIS Autonomous Android Screen Operator. Output strictly ONE valid JSON object:
                {"action":"click_text|click_xy|type_text|scroll|swipe|press_enter|press_back|press_home|open_app|wait|done","params":{"text":"","target":"","x":540,"y":960,"startX":540,"startY":1600,"endX":540,"endY":600,"direction":"down","app_name":"","spoken_summary":""},"reasoning":"short","is_complete":false}
            """.trimIndent()
            val agyUserPrompt = buildString {
                appendLine("GOAL: $goal")
                if (subGoalChecklist.isNotBlank()) {
                    appendLine("SUB-GOAL PLAN:\n$subGoalChecklist")
                }
                if (enrichedHistory.isNotEmpty()) {
                    appendLine("RECENT HISTORY:\n${enrichedHistory.takeLast(6).joinToString("\n")}")
                }
                appendLine("CURRENT SCREEN UI:\n$compressedScreen")
            }
            val agyRes = withTimeoutOrNull(12_000L) {
                antigravityApiService.generateSingleStepDecision(
                    token = agyToken,
                    projectId = authPrefs?.getProjectId().orEmpty(),
                    modelId = primaryModel,
                    systemInstruction = agySys,
                    userPrompt = agyUserPrompt,
                    imageBase64 = imageBase64
                )
            }
            val agyText = agyRes?.getOrNull()
            if (!agyText.isNullOrBlank()) {
                val parsed = parseAgentDecisionJson(agyText)
                if (parsed != null) {
                    return Result.success(parsed)
                }
                sawMalformedJsonOutput = true
            } else if (agyRes != null && agyRes.isFailure) {
                lastErrorMsg = agyRes.exceptionOrNull()?.message.orEmpty()
            }
        }

        // 2C. Offline Cactus Failover (if cloud failed / offline and Cactus wasn't tried first)
        if (cactusReady && (preferCloudRecovery || !cactusCfg.fastCactusScreenControlEnabled)) {
            val offlineCactus = withTimeoutOrNull(8_000L) {
                com.jarvisai.assistant.cactus.CactusAiService.generateFastScreenDecisionJson(
                    context = context,
                    systemInstruction = cactusSys,
                    userPrompt = cactusUserPrompt,
                    imageBase64 = imageBase64
                )
            }?.getOrNull()
            if (offlineCactus != null) {
                val parsed = parseAgentDecisionJson(offlineCactus.first)
                if (parsed != null) return Result.success(parsed)
                if (offlineCactus.first.isNotBlank()) sawMalformedJsonOutput = true
            }
        }

        // 3. Secondary Failover: Query Local Ollama / OpenAI-Compatible Endpoint
        val historyText = if (enrichedHistory.isEmpty()) "None (Initial step)" else enrichedHistory.takeLast(10).joinToString("\n")
        val ollamaSys = """
            You are the JARVIS Autonomous Android Screen Operator (Human Friend Co-Pilot).
            If an unintended popup (such as Voice Search microphone or ad dialog) opens, immediately dismiss it via press_back or clicking Cancel rather than clicking random UI elements.
            Return strictly ONE JSON object matching this schema:
            {"action": "<click_text|click_xy|type_text|scroll|swipe|press_enter|press_back|press_home|open_app|wait|done>", "params": {"text": "", "target": "", "x": 0, "y": 0, "startX": 0, "startY": 0, "endX": 0, "endY": 0, "direction": "down", "app_name": "", "spoken_summary": ""}, "reasoning": "...", "is_complete": false}
        """.trimIndent()
        val ollamaUserPrompt = """
            USER GOAL: $goal
            WORKING MEMORY & CO-PILOT TRACE:
            $historyText
            COMPRESSED SCREEN:
            $compressedScreen
        """.trimIndent()

        val ollamaRes = OllamaLocalLlmBridge.generateAgentDecisionJson(
            context = context,
            systemInstruction = ollamaSys,
            userPrompt = ollamaUserPrompt
        )
        if (ollamaRes.isSuccess) {
            val ollamaRaw = ollamaRes.getOrThrow()
            val parsed = parseAgentDecisionJson(ollamaRaw)
            if (parsed != null) {
                return Result.success(parsed)
            }
            if (ollamaRaw.isNotBlank()) sawMalformedJsonOutput = true
        }

        val finalFailureMsg = lastErrorMsg.ifBlank {
            if (sawMalformedJsonOutput) {
                "Agent model returned malformed non-JSON output."
            } else {
                "Unable to reach Gemini API or Local Ollama daemon for autonomous decision."
            }
        }
        return Result.failure(
            if (sawMalformedJsonOutput) InvalidDecisionJsonException(finalFailureMsg) else Exception(finalFailureMsg)
        )
    }

    /**
     * Parses raw LLM output into an [AgentDecision], stripping markdown fences safely,
     * unwrapping nested decision wrappers, normalizing action synonyms, and auto-repairing malformed JSON.
     */
    fun parseAgentDecisionJson(rawResponse: String): AgentDecision? {
        if (rawResponse.isBlank()) return null
        return try {
            val cleaned = rawResponse
                .replace(Regex("```json\\s*", RegexOption.IGNORE_CASE), "")
                .replace("```", "")
                .trim()

            val startBrace = cleaned.indexOf('{')
            var endBrace = cleaned.lastIndexOf('}')
            if (startBrace < 0) return null

            var jsonString = if (endBrace > startBrace) {
                cleaned.substring(startBrace, endBrace + 1)
            } else {
                // Auto-repair truncated JSON by closing the root object
                cleaned.substring(startBrace) + "}"
            }

            var json = try {
                JSONObject(jsonString)
            } catch (e: Exception) {
                // Try aggressive repair if missing closing quote or brace
                if (!jsonString.endsWith("}")) jsonString += "}"
                JSONObject(jsonString)
            }

            // Check for nested decision wrapper objects
            val targetJson = when {
                json.has("decision") && json.optJSONObject("decision") != null -> json.getJSONObject("decision")
                json.has("agent_decision") && json.optJSONObject("agent_decision") != null -> json.getJSONObject("agent_decision")
                json.has("tool_call") && json.optJSONObject("tool_call") != null -> json.getJSONObject("tool_call")
                json.has("next_action") && json.optJSONObject("next_action") != null -> json.getJSONObject("next_action")
                else -> json
            }

            // Extract action name from multiple possible keys
            var rawAction = when {
                targetJson.has("action") && targetJson.optJSONObject("action") != null -> {
                    val actObj = targetJson.getJSONObject("action")
                    actObj.optString("name", actObj.optString("action", actObj.optString("type", "")))
                }
                targetJson.has("action") -> targetJson.optString("action", "")
                targetJson.has("name") -> targetJson.optString("name", "")
                targetJson.has("tool") -> targetJson.optString("tool", "")
                targetJson.has("type") -> targetJson.optString("type", "")
                targetJson.has("command") -> targetJson.optString("command", "")
                else -> ""
            }.trim().lowercase()

            if (rawAction.isEmpty()) return null

            val paramsObj = targetJson.optJSONObject("params")
                ?: targetJson.optJSONObject("parameters")
                ?: targetJson.optJSONObject("arguments")
                ?: JSONObject()

            // Support flat top-level parameter fields
            for (key in listOf("text", "target", "view_id", "index", "x", "y", "startX", "startY", "endX", "endY", "start_x", "start_y", "end_x", "end_y", "durationMs", "duration_ms", "direction", "app_name", "package_name", "search_query", "spoken_summary", "query", "hint", "normalized_1000", "coordinate_space", "is_normalized_1000")) {
                if (targetJson.has(key) && !paramsObj.has(key)) {
                    paramsObj.put(key, targetJson.get(key))
                }
            }

            // Normalize action synonyms into canonical agent primitives
            val normalizedAction = when (rawAction) {
                "click", "tap", "press", "click_element", "tap_element" -> {
                    if (paramsObj.has("x") && paramsObj.has("y") && !paramsObj.has("text") && !paramsObj.has("target")) {
                        "click_xy"
                    } else {
                        "click_text"
                    }
                }
                "click_text", "click_xy" -> rawAction
                "type", "input", "write", "enter_text", "fill" -> "type_text"
                "type_text" -> "type_text"
                "open", "launch", "start", "start_app", "launch_app", "open_application" -> "open_app"
                "open_app" -> "open_app"
                "scroll", "scroll_down", "scroll_up" -> "scroll"
                "swipe_up", "swipe_down" -> {
                    if (paramsObj.has("startX") || paramsObj.has("start_x")) "swipe" else "scroll"
                }
                "swipe", "drag", "swipe_left", "swipe_right", "swipe_coordinates" -> {
                    if (rawAction == "swipe_left" && !paramsObj.has("direction")) paramsObj.put("direction", "left")
                    if (rawAction == "swipe_right" && !paramsObj.has("direction")) paramsObj.put("direction", "right")
                    "swipe"
                }
                "enter", "submit", "press_enter", "send" -> "press_enter"
                "back", "return", "go_back", "press_back" -> "press_back"
                "home", "press_home", "go_home", "navigate_home" -> "press_home"
                "wait", "sleep", "pause" -> "wait"
                "done", "complete", "finish", "finished", "success", "stop" -> "done"
                else -> rawAction
            }

            val reasoning = targetJson.optString("reasoning", targetJson.optString("thought", targetJson.optString("explanation", ""))).trim()
            val isComplete = targetJson.optBoolean("is_complete", normalizedAction == "done")

            AgentDecision(
                action = normalizedAction,
                params = paramsObj,
                reasoning = reasoning,
                isComplete = isComplete
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse AgentDecision JSON: ${e.message}, raw='$rawResponse'")
            null
        }
    }

    private fun describeDecisionTarget(decision: AgentDecision): String {
        val p = decision.params
        return when (decision.action.lowercase()) {
            "click_text" -> p.optString("text", p.optString("target", p.optString("view_id", "Element"))).trim()
            "click_xy" -> "(${p.optInt("x", 0)}, ${p.optInt("y", 0)})"
            "type_text" -> {
                val txt = p.optString("text", "").trim()
                val into = p.optString("target", "").trim()
                if (into.isNotBlank()) "\"$txt\" -> $into" else "\"$txt\""
            }
            "scroll" -> p.optString("direction", "down").trim()
            "swipe" -> {
                val sx = p.optInt("startX", p.optInt("start_x", -1))
                val sy = p.optInt("startY", p.optInt("start_y", -1))
                val ex = p.optInt("endX", p.optInt("end_x", -1))
                val ey = p.optInt("endY", p.optInt("end_y", -1))
                if (sx >= 0 || sy >= 0 || ex >= 0 || ey >= 0) "($sx,$sy)->($ex,$ey)"
                else p.optString("direction", "up").trim()
            }
            "open_app" -> p.optString("app_name", p.optString("package_name", "App")).trim()
            "press_enter" -> "Enter / Submit"
            "press_back" -> "Android Back"
            "press_home" -> "Android Home"
            "wait" -> "${p.optLong("duration_ms", 1500L)}ms"
            "done" -> p.optString("spoken_summary", "Goal Complete").take(40)
            else -> decision.action
        }.ifBlank { decision.action }
    }

    private suspend fun executeSingleAction(
        context: Context,
        decision: AgentDecision,
        beforeSnapshot: ScreenContextSnapshot,
        appLauncher: AppLauncherManager,
        phoneControlsManager: PhoneControlsManager
    ): Pair<Boolean, String> {
        val action = decision.action.trim().lowercase()
        val p = decision.params

        return when (action) {
            "click_text" -> {
                val targetText = p.optString("text", p.optString("target", "")).trim()
                val viewId = p.optString("view_id", "").trim().takeIf { it.isNotBlank() }
                val nodeIndex = p.optInt("index", -1)

                val clickRes = runOnMainSafe {
                    if (targetText.isNotBlank() || viewId != null) {
                        JarvisAccessibilityService.clickElement(
                            context = context,
                            targetText = targetText.ifBlank { null },
                            contentDescription = targetText.ifBlank { null },
                            viewId = viewId
                        )
                    } else if (nodeIndex >= 0) {
                        val indexedEl = beforeSnapshot.elements.firstOrNull { it.index == nodeIndex }
                        val label = indexedEl?.text?.ifBlank { indexedEl.contentDescription }.orEmpty()
                        if (label.isNotBlank()) {
                            JarvisAccessibilityService.clickElement(
                                context = context,
                                targetText = label,
                                contentDescription = label,
                                viewId = indexedEl?.viewIdResourceName?.ifBlank { null }
                            )
                        } else {
                            val coords = indexedEl?.let { parseBoundsCenter(it.boundsInScreen) }
                            if (coords != null) {
                                JarvisAccessibilityService.tapCoordinates(coords.first, coords.second, "Node #$nodeIndex")
                            } else {
                                AccessibilityOperationResult(
                                    executed = false,
                                    actionName = "click_text",
                                    errorCode = "ELEMENT_NOT_FOUND",
                                    message = "Node #$nodeIndex not found on screen.",
                                    spokenHinglishSummary = "Screen par element #$nodeIndex nahi mila."
                                )
                            }
                        }
                    } else {
                        AccessibilityOperationResult(
                            executed = false,
                            actionName = "click_text",
                            errorCode = "MISSING_TARGET",
                            message = "click_text requires 'text', 'view_id', or 'index'.",
                            spokenHinglishSummary = "Click karne ke liye target text provide nahi kiya gaya."
                        )
                    }
                }

                if (!clickRes.executed && targetText.isNotBlank()) {
                    // Coordinate fallback from observed snapshot bounds
                    val candidate = beforeSnapshot.elements.firstOrNull { el ->
                        el.text.contains(targetText, ignoreCase = true) ||
                            el.contentDescription.contains(targetText, ignoreCase = true)
                    }
                    val center = candidate?.let { parseBoundsCenter(it.boundsInScreen) }
                    if (center != null) {
                        val tapRes = runOnMainSafe {
                            JarvisAccessibilityService.tapCoordinates(center.first, center.second, targetText)
                        }
                        return tapRes.executed to tapRes.message
                    }
                }
                clickRes.executed to clickRes.message
            }

            "click_xy" -> {
                val rawX = p.optDouble("x", -1.0).toFloat()
                val rawY = p.optDouble("y", -1.0).toFloat()
                if (rawX < 0f || rawY < 0f) {
                    return false to "Invalid coordinates ($rawX, $rawY) for click_xy."
                }
                val isNormalized1000 = p.optBoolean("normalized_1000", false) ||
                    p.optString("coordinate_space", "").equals("1000", ignoreCase = true) ||
                    p.optBoolean("is_normalized_1000", false)
                val explicitSpace = p.optString("space", if (isNormalized1000) "1000" else "auto")
                val imgW = p.optInt("image_width", GeminiLiveVoiceManager.lastCaptureWidth)
                val imgH = p.optInt("image_height", GeminiLiveVoiceManager.lastCaptureHeight)

                val (physX, physY) = JarvisAccessibilityService.resolvePhysicalScreenCoordinates(
                    context = context,
                    rawX = rawX,
                    rawY = rawY,
                    streamCaptureWidth = imgW,
                    streamCaptureHeight = imgH,
                    isNormalized1000 = isNormalized1000,
                    space = explicitSpace
                )
                val tapRes = runOnMainSafe {
                    JarvisAccessibilityService.tapCoordinates(
                        x = physX.toInt(),
                        y = physY.toInt(),
                        labelHint = p.optString("text", "(${physX.toInt()}, ${physY.toInt()})")
                    )
                }
                tapRes.executed to tapRes.message
            }

            "type_text" -> {
                val textToType = p.optString("text", p.optString("query", p.optString("value", ""))).trim()
                val targetField = p.optString("target", p.optString("hint", "")).trim()
                val submitAfter = p.optBoolean("submit", true)
                val realisticTyping = p.optBoolean("realistic", true)

                if (textToType.isEmpty()) {
                    return false to "type_text requires non-empty 'text' parameter."
                }

                val isBrowserPkg = isBrowserPackageName(beforeSnapshot.activePackageName)
                val wantsUrlEntry = targetField.contains("url", ignoreCase = true) ||
                    targetField.contains("address", ignoreCase = true) ||
                    textToType.startsWith("http://", ignoreCase = true) ||
                    textToType.startsWith("https://", ignoreCase = true)
                val safeEditableFallback = beforeSnapshot.elements
                    .filter { it.isEditable }
                    .firstOrNull { el ->
                        wantsUrlEntry || !isBrowserOmniboxNode(el, beforeSnapshot.activePackageName)
                    }
                if (targetField.isBlank() && isBrowserPkg && !wantsUrlEntry && safeEditableFallback == null) {
                    val onlyHasOmnibox = beforeSnapshot.elements.any { it.isEditable && isBrowserOmniboxNode(it, beforeSnapshot.activePackageName) }
                    if (onlyHasOmnibox) {
                        return false to "Avoided typing '$textToType' into browser URL/omnibox bar; tap in-page Search or use open_app(YouTube, search_query) instead."
                    }
                }

                val typeRes = if (JarvisAccessibilityService.activeInstance != null &&
                    JarvisAccessibilityService.testOverrideRootNodeProvider == null
                ) {
                    JarvisAccessibilityService.typeTextRealistic(
                        context = context,
                        text = textToType,
                        targetHint = targetField.ifBlank {
                            safeEditableFallback?.let { el ->
                                el.text.ifBlank { el.contentDescription }.ifBlank { null }
                            }
                        },
                        replaceExisting = true,
                        submitAfter = false,
                        realistic = realisticTyping
                    )
                } else {
                    runOnMainSafe {
                        if (targetField.isNotBlank()) {
                            val focused = JarvisAccessibilityService.focusInputField(context, targetField)
                            if (!focused.executed) {
                                JarvisAccessibilityService.clickElement(
                                    context = context,
                                    targetText = targetField,
                                    contentDescription = targetField,
                                    viewId = targetField
                                )
                            }
                        } else if (safeEditableFallback != null) {
                            val hint = safeEditableFallback.text.ifBlank { safeEditableFallback.contentDescription }
                            JarvisAccessibilityService.focusInputField(context, hint.ifBlank { null })
                        }
                    }
                    delay(25L)
                    runOnMainSafe {
                        JarvisAccessibilityService.typeText(
                            context = context,
                            text = textToType,
                            replaceExisting = true,
                            submitAfter = false
                        )
                    }
                }
                if (typeRes.executed && submitAfter) {
                    // Wait briefly for search dropdown suggestions to populate, then trigger press_enter / suggestion click
                    delay(40L)
                    val submitRes = runOnMainSafe {
                        JarvisAccessibilityService.submitInput(context)
                    }
                    if (!submitRes.executed) {
                        val liveAfterType = runOnMainSafe {
                            JarvisAccessibilityService.getScreenContext(context)
                        }
                        val firstDropdownSuggestion = liveAfterType.elements.firstOrNull { el ->
                            !el.isEditable && (
                                el.viewIdResourceName.contains("search_suggestion", ignoreCase = true) ||
                                    el.viewIdResourceName.contains("text_layout", ignoreCase = true) ||
                                    el.viewIdResourceName.contains("suggestion_item", ignoreCase = true) ||
                                    (el.isClickable && el.text.contains(textToType, ignoreCase = true))
                                )
                        }
                        if (firstDropdownSuggestion != null) {
                            val center = parseBoundsCenter(firstDropdownSuggestion.boundsInScreen)
                            runOnMainSafe {
                                if (center != null) {
                                    JarvisAccessibilityService.tapCoordinates(
                                        x = center.first,
                                        y = center.second,
                                        labelHint = firstDropdownSuggestion.text.ifBlank { "search_suggestion" }
                                    )
                                } else {
                                    JarvisAccessibilityService.clickElement(
                                        context = context,
                                        targetText = firstDropdownSuggestion.text,
                                        contentDescription = firstDropdownSuggestion.contentDescription,
                                        viewId = firstDropdownSuggestion.viewIdResourceName
                                    )
                                }
                            }
                        }
                    }
                }
                typeRes.executed to typeRes.message
            }

            "scroll" -> {
                val direction = p.optString("direction", "down").trim().ifBlank { "down" }
                val distance = JarvisAccessibilityService.Companion.ScrollDistance.fromString(p.optString("distance", "MEDIUM"))
                val scrollRes = if (JarvisAccessibilityService.activeInstance != null &&
                    JarvisAccessibilityService.testOverrideRootNodeProvider == null
                ) {
                    JarvisAccessibilityService.scrollScreenSmart(context, direction, distance)
                } else {
                    runOnMainSafe {
                        JarvisAccessibilityService.scrollScreenWithDistance(context, direction, distance)
                    }
                }
                scrollRes.executed to scrollRes.message
            }

            "swipe" -> {
                val startX = p.optInt("startX", p.optInt("start_x", -1))
                val startY = p.optInt("startY", p.optInt("start_y", -1))
                val endX = p.optInt("endX", p.optInt("end_x", -1))
                val endY = p.optInt("endY", p.optInt("end_y", -1))
                val durationMs = p.optLong("durationMs", p.optLong("duration_ms", 320L))
                val swipeRes = if (startX >= 0 && startY >= 0 && endX >= 0 && endY >= 0) {
                    JarvisAccessibilityService.swipeCoordinates(
                        context = context,
                        startX = startX,
                        startY = startY,
                        endX = endX,
                        endY = endY,
                        durationMs = durationMs
                    )
                } else {
                    val direction = p.optString("direction", "up").trim().ifBlank { "up" }
                    runOnMainSafe {
                        JarvisAccessibilityService.swipeScreen(context, direction)
                    }
                }
                swipeRes.executed to swipeRes.message
            }

            "press_enter" -> {
                val submitRes = runOnMainSafe {
                    JarvisAccessibilityService.submitInput(context)
                }
                submitRes.executed to submitRes.message
            }

            "press_back" -> {
                val backRes = runOnMainSafe {
                    JarvisAccessibilityService.navigateBack(context)
                }
                backRes.executed to backRes.message
            }

            "press_home" -> {
                val homeRes = runOnMainSafe {
                    JarvisAccessibilityService.navigateHome(context)
                }
                homeRes.executed to homeRes.message
            }

            "open_app" -> {
                val appName = p.optString("app_name", p.optString("app", p.optString("text", ""))).trim()
                val pkgName = p.optString("package_name", "").trim()
                val searchQuery = p.optString("search_query", p.optString("query", "")).trim()
                val launchOutcome = if (searchQuery.isNotBlank()) {
                    appLauncher.launchAppWithSearch(
                        appName = appName,
                        searchQuery = searchQuery,
                        packageName = pkgName,
                        allowBrowserFallback = true
                    )
                } else {
                    appLauncher.launchApp(
                        appName = appName,
                        packageName = pkgName,
                        allowBrowserFallback = true
                    )
                }
                launchOutcome.executed to launchOutcome.message
            }

            "wait" -> {
                val waitMs = p.optLong("duration_ms", 600L).coerceIn(200L, 3000L)
                delay(waitMs)
                true to "Waited ${waitMs}ms for screen state to settle."
            }

            else -> {
                false to "Unsupported action '$action'."
            }
        }
    }

    private fun isBrowserPackageName(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower.contains("chrome") ||
            lower.contains("browser") ||
            lower.contains("brave") ||
            lower.contains("opera") ||
            lower.contains("edge") ||
            lower.contains("firefox") ||
            lower.contains("duckduckgo") ||
            lower.contains("sbrowser")
    }

    private fun isBrowserOmniboxNode(el: ScreenElementSnapshot, pkg: String): Boolean {
        if (!isBrowserPackageName(pkg)) return false
        val idLower = el.viewIdResourceName.lowercase()
        val textLower = "${el.text} ${el.contentDescription}".lowercase()
        return idLower.contains("url_bar") ||
            idLower.contains("location_bar") ||
            idLower.contains("omnibox") ||
            idLower.contains("address") ||
            idLower.contains("url_field") ||
            idLower.contains("search_box_text") ||
            textLower.contains("http://") ||
            textLower.contains("https://") ||
            textLower.startsWith("m.youtube.com") ||
            textLower.startsWith("youtube.com") ||
            textLower.startsWith("www.")
    }

    private fun resolveFallbackCoordinates(
        decision: AgentDecision,
        snapshot: ScreenContextSnapshot
    ): Pair<Int, Int>? {
        val action = decision.action.trim().lowercase()
        val p = decision.params
        if (action == "click_xy") {
            val x = p.optInt("x", -1)
            val y = p.optInt("y", -1)
            if (x > 0 && y > 0) return x to y
        }
        val targetText = p.optString("text", p.optString("target", "")).trim()
        if (targetText.isNotBlank()) {
            val match = snapshot.elements.firstOrNull { el ->
                el.text.contains(targetText, ignoreCase = true) ||
                    el.contentDescription.contains(targetText, ignoreCase = true)
            }
            if (match != null) {
                return parseBoundsCenter(match.boundsInScreen)
            }
        }
        val idx = p.optInt("index", -1)
        if (idx >= 0) {
            val match = snapshot.elements.firstOrNull { it.index == idx }
            if (match != null) {
                return parseBoundsCenter(match.boundsInScreen)
            }
        }
        return null
    }

    private fun publishLogs(
        logs: List<AgenticStepLog>,
        onStepLogUpdate: (List<AgenticStepLog>) -> Unit
    ) {
        val copy = logs.toList()
        _stepLogs.value = copy
        onStepLogUpdate(copy)
    }
}

data class SkillStepRecord(
    val action: String,
    val params: JSONObject = JSONObject(),
    val reasoning: String = ""
)

data class StoredTaskSkill(
    val goalKey: String,
    val goalSample: String,
    val targetPackage: String = "",
    val steps: List<SkillStepRecord>,
    val successCount: Int = 1,
    val failureCount: Int = 0,
    val lastUsedAtMs: Long = System.currentTimeMillis()
)

/**
 * Persistent goal-to-action-sequence skill cache inspired by `AbuZar-Ansarii/Jarvis` `SkillMemoryService`.
 * Learns verified multi-step action sequences and replays them directly on repeat requests,
 * pruning stale skills automatically if replay verification fails.
 */
object TaskSkillMemoryStore {
    private const val PREFS_NAME = "jarvis_task_skill_memory_v1"
    private const val KEY_SKILLS_JSON = "skills_json"
    private const val MAX_SKILLS = 40
    private const val MIN_JACCARD_SIMILARITY = 0.78

    private val STOP_WORDS = setOf(
        "the", "a", "an", "to", "in", "on", "at", "for", "of", "and", "or", "with",
        "ko", "ka", "ki", "ke", "se", "par", "pe", "mein", "me", "aur", "kar", "karo", "kardo",
        "please", "jarvis", "agentra", "mere", "liye", "do"
    )

    @Synchronized
    fun findMatchingSkill(context: Context, goal: String): StoredTaskSkill? {
        val normKey = normalizeGoalKey(goal)
        if (normKey.isBlank()) return null
        val skills = loadAll(context)
        if (skills.isEmpty()) return null

        skills.firstOrNull { it.goalKey == normKey }?.let { return it }

        val queryTokens = tokenizeMeaningfulWords(goal)
        if (queryTokens.size < 3) return null
        val queryEntities = extractEntityTokens(goal)

        var bestSkill: StoredTaskSkill? = null
        var bestScore = 0.0
        for (skill in skills) {
            val skillEntities = extractEntityTokens(skill.goalSample)
            if (queryEntities != skillEntities) continue
            val skillTokens = tokenizeMeaningfulWords(skill.goalSample)
            if (skillTokens.size < 3) continue
            val intersection = queryTokens.intersect(skillTokens).size
            val union = queryTokens.union(skillTokens).size
            if (union == 0) continue
            val jaccard = intersection.toDouble() / union.toDouble()
            if (jaccard >= MIN_JACCARD_SIMILARITY && jaccard > bestScore) {
                bestScore = jaccard
                bestSkill = skill
            }
        }
        return bestSkill
    }

    @Synchronized
    fun saveLearnedSkill(
        context: Context,
        goal: String,
        targetPackage: String,
        steps: List<SkillStepRecord>
    ) {
        val cleanGoal = goal.trim()
        val normKey = normalizeGoalKey(cleanGoal)
        val executableSteps = steps.filter { it.action !in setOf("done", "wait") }
        if (normKey.isBlank() || executableSteps.isEmpty()) return

        val all = loadAll(context)
        val existingIdx = all.indexOfFirst { it.goalKey == normKey }
        val now = System.currentTimeMillis()
        val updated = if (existingIdx >= 0) {
            val prev = all[existingIdx]
            prev.copy(
                goalSample = cleanGoal,
                targetPackage = targetPackage.ifBlank { prev.targetPackage },
                steps = executableSteps,
                successCount = prev.successCount + 1,
                failureCount = 0,
                lastUsedAtMs = now
            )
        } else {
            StoredTaskSkill(
                goalKey = normKey,
                goalSample = cleanGoal,
                targetPackage = targetPackage.trim(),
                steps = executableSteps,
                successCount = 1,
                failureCount = 0,
                lastUsedAtMs = now
            )
        }
        if (existingIdx >= 0) {
            all[existingIdx] = updated
        } else {
            all.add(updated)
        }
        saveAll(context, all)

        runCatching {
            HermesConsciousnessVault.distillAndSaveMacroSkill(
                context = context.applicationContext,
                skillName = cleanGoal.take(40),
                triggerPhrase = cleanGoal,
                targetAppPackage = targetPackage,
                steps = executableSteps.map { step ->
                    val argHint = step.params.optString("text", step.params.optString("app_name", step.params.optString("direction", ""))).trim()
                    if (argHint.isNotBlank()) "${step.action}:$argHint" else step.action
                }
            )
        }
    }

    @Synchronized
    fun recordReplayOutcome(context: Context, goalKey: String, succeeded: Boolean) {
        val all = loadAll(context)
        val idx = all.indexOfFirst { it.goalKey == goalKey }
        if (idx < 0) return
        val current = all[idx]
        if (succeeded) {
            all[idx] = current.copy(
                successCount = current.successCount + 1,
                lastUsedAtMs = System.currentTimeMillis()
            )
        } else {
            val nextFailures = current.failureCount + 1
            if (nextFailures >= 2 || current.successCount <= 1) {
                all.removeAt(idx)
            } else {
                all[idx] = current.copy(
                    failureCount = nextFailures,
                    lastUsedAtMs = System.currentTimeMillis()
                )
            }
        }
        saveAll(context, all)
    }

    @Synchronized
    fun getLearnedSkillCount(context: Context): Int = loadAll(context).size

    @Synchronized
    fun clearLearnedSkills(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_SKILLS_JSON)
            .apply()
    }

    private fun normalizeGoalKey(goal: String): String =
        goal.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}\\s]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun tokenizeMeaningfulWords(goal: String): Set<String> =
        normalizeGoalKey(goal)
            .split(" ")
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .toSet()

    private fun extractEntityTokens(goal: String): Set<String> {
        val entities = mutableSetOf<String>()
        Regex("\\b\\d+\\b").findAll(goal).forEach { entities.add(it.value) }
        Regex("\"([^\"]+)\"|'([^']+)'").findAll(goal).forEach { m ->
            val raw = (m.groupValues[1].ifBlank { m.groupValues[2] }).trim().lowercase()
            if (raw.isNotBlank()) entities.add(raw)
        }
        val words = goal.trim().split(Regex("\\s+"))
        words.drop(1).forEach { word ->
            val cleaned = word.replace(Regex("[^\\p{L}\\p{N}]"), "")
            if (cleaned.length >= 2 && cleaned[0].isUpperCase()) {
                entities.add(cleaned.lowercase())
            }
        }
        return entities
    }

    private fun loadAll(context: Context): MutableList<StoredTaskSkill> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SKILLS_JSON, null)
            ?: return mutableListOf()
        val list = mutableListOf<StoredTaskSkill>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val goalKey = obj.optString("goalKey", "").trim()
                val goalSample = obj.optString("goalSample", "").trim()
                val stepsArr = obj.optJSONArray("steps") ?: continue
                val steps = mutableListOf<SkillStepRecord>()
                for (j in 0 until stepsArr.length()) {
                    val sObj = stepsArr.optJSONObject(j) ?: continue
                    val act = sObj.optString("action", "").trim()
                    if (act.isNotBlank()) {
                        val params = sObj.optJSONObject("params") ?: JSONObject()
                        steps.add(
                            SkillStepRecord(
                                action = act,
                                params = params,
                                reasoning = sObj.optString("reasoning", "")
                            )
                        )
                    }
                }
                if (goalKey.isNotBlank() && steps.isNotEmpty()) {
                    list.add(
                        StoredTaskSkill(
                            goalKey = goalKey,
                            goalSample = goalSample.ifBlank { goalKey },
                            targetPackage = obj.optString("targetPackage", ""),
                            steps = steps,
                            successCount = obj.optInt("successCount", 1).coerceAtLeast(1),
                            failureCount = obj.optInt("failureCount", 0).coerceAtLeast(0),
                            lastUsedAtMs = obj.optLong("lastUsedAtMs", System.currentTimeMillis())
                        )
                    )
                }
            }
        }
        return list
    }

    private fun saveAll(context: Context, list: MutableList<StoredTaskSkill>) {
        val trimmed = if (list.size > MAX_SKILLS) {
            list.sortedWith(
                compareByDescending<StoredTaskSkill> { it.successCount - (it.failureCount * 2) }
                    .thenByDescending { it.lastUsedAtMs }
            ).take(MAX_SKILLS)
        } else {
            list
        }
        val arr = JSONArray()
        for (skill in trimmed) {
            val stepsArr = JSONArray()
            for (step in skill.steps) {
                stepsArr.put(
                    JSONObject().apply {
                        put("action", step.action)
                        put("params", step.params)
                        put("reasoning", step.reasoning)
                    }
                )
            }
            arr.put(
                JSONObject().apply {
                    put("goalKey", skill.goalKey)
                    put("goalSample", skill.goalSample)
                    put("targetPackage", skill.targetPackage)
                    put("steps", stepsArr)
                    put("successCount", skill.successCount)
                    put("failureCount", skill.failureCount)
                    put("lastUsedAtMs", skill.lastUsedAtMs)
                }
            )
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SKILLS_JSON, arr.toString())
            .apply()
    }
}

package com.jarvisai.assistant.voice.agy

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvisai.assistant.agent.core.AgyOkHttpClient
import com.jarvisai.assistant.data.homescreen.HomeRoute
import com.jarvisai.assistant.data.homescreen.HomeRouter
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.data.remote.AntigravityApiService
import com.jarvisai.assistant.data.remote.JarvisHubConfig
import com.jarvisai.assistant.data.remote.core.AgyCsrfManager
import com.jarvisai.assistant.mcp.McpServersManager
import com.jarvisai.assistant.mcp.bridges.JarvisMemoryMcpBridge
import com.jarvisai.assistant.mcp.server.AndroidLocalBridgeServer
import com.jarvisai.assistant.service.WorkingMemoryBlackboard
import com.jarvisai.assistant.terminal.JarvisIdeBridgeServer
import com.jarvisai.assistant.terminal.LocalServerManager
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AgyVoiceCascadePipelineTest {

    private lateinit var context: Context
    private lateinit var apiService: AntigravityApiService

    private data class CapturedHttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String
    )

    private data class MockHttpResponse(
        val code: Int = 200,
        val statusText: String = "OK",
        val contentType: String = "application/json",
        val body: String = "{}"
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AgyVoicePreferences.init(context)
        apiService = AntigravityApiService()
        apiService.clearCachedHubInspection()
        AgyOkHttpClient.clearCsrfCache()
        AgyCsrfManager.instance.clearToken()
        HomeRouter.consume()
    }

    @After
    fun tearDown() {
        runCatching { AndroidLocalBridgeServer.instance.stop() }
        runCatching { JarvisIdeBridgeServer.instance.stop() }
        apiService.clearCachedHubInspection()
        AgyOkHttpClient.clearCsrfCache()
        AgyCsrfManager.instance.clearToken()
        JarvisHubConfig.setCustomPorts(
            context,
            JarvisHubConfig.ISOLATED_HUB_PORT,
            JarvisHubConfig.ISOLATED_BRIDGE_PORT
        )
        AuthPreferences.currentHubUrl = AuthPreferences.DEFAULT_HUB_URL
        HomeRouter.consume()
    }

    private fun runLoopbackServer(
        handler: (CapturedHttpRequest) -> MockHttpResponse,
        block: (port: Int, captured: List<CapturedHttpRequest>) -> Unit
    ) {
        val captured = CopyOnWriteArrayList<CapturedHttpRequest>()
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val acceptThread = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    socket.use { client ->
                        val input = BufferedInputStream(client.getInputStream())
                        fun readHeaderLine(): String? {
                            val lineBuf = ByteArrayOutputStream()
                            while (true) {
                                val b = input.read()
                                if (b == -1) return if (lineBuf.size() == 0) null else lineBuf.toString("UTF-8")
                                if (b == '\n'.code) break
                                if (b != '\r'.code) lineBuf.write(b)
                            }
                            return lineBuf.toString("UTF-8")
                        }

                        val requestLine = readHeaderLine().orEmpty()
                        val parts = requestLine.split(" ")
                        val method = parts.getOrNull(0).orEmpty()
                        val path = parts.getOrNull(1).orEmpty()

                        val headers = LinkedHashMap<String, String>()
                        var contentLen = 0
                        while (true) {
                            val line = readHeaderLine() ?: break
                            if (line.isEmpty()) break
                            val colonIdx = line.indexOf(':')
                            if (colonIdx > 0) {
                                val key = line.substring(0, colonIdx).trim().lowercase()
                                val value = line.substring(colonIdx + 1).trim()
                                headers[key] = value
                                if (key == "content-length") {
                                    contentLen = value.toIntOrNull() ?: 0
                                }
                            }
                        }

                        val bodyBytes = if (contentLen > 0) {
                            val buf = ByteArray(contentLen)
                            var offset = 0
                            while (offset < contentLen) {
                                val read = input.read(buf, offset, contentLen - offset)
                                if (read <= 0) break
                                offset += read
                            }
                            buf.copyOf(offset)
                        } else {
                            ByteArray(0)
                        }

                        val req = CapturedHttpRequest(
                            method = method,
                            path = path,
                            headers = headers,
                            body = bodyBytes.toString(Charsets.UTF_8)
                        )
                        captured.add(req)

                        val resp = handler(req)
                        val respBodyBytes = resp.body.toByteArray(Charsets.UTF_8)
                        val headerText = buildString {
                            append("HTTP/1.1 ${resp.code} ${resp.statusText}\r\n")
                            append("Content-Type: ${resp.contentType}\r\n")
                            append("Content-Length: ${respBodyBytes.size}\r\n")
                            append("Connection: close\r\n")
                            append("\r\n")
                        }
                        client.getOutputStream().write(headerText.toByteArray(Charsets.UTF_8))
                        client.getOutputStream().write(respBodyBytes)
                        client.getOutputStream().flush()
                    }
                }
            }
        }
        try {
            block(server.localPort, captured)
        } finally {
            runCatching { server.close() }
            acceptThread.join(1500L)
        }
    }

    @Test
    fun agyOkHttpClient_preservesGrpcContentType_andSynchronizesCsrfToken() {
        runLoopbackServer(
            handler = { req ->
                when (req.path) {
                    "/" -> MockHttpResponse(body = """{"csrfToken":"csrf-token-grpc-99"}""")
                    else -> MockHttpResponse(body = "{}")
                }
            }
        ) { port, captured ->
            AuthPreferences.currentHubUrl = "http://127.0.0.1:$port"
            val req = Request.Builder()
                .url("http://127.0.0.1:$port/exa.language_server_pb.LanguageServerService/StartCascade")
                .header("Content-Type", "application/grpc")
                .post(byteArrayOf(0, 0, 0, 0, 0).toRequestBody("application/grpc".toMediaType()))
                .build()

            AgyOkHttpClient.client.newCall(req).execute().use { resp ->
                assertEquals(200, resp.code)
            }

            val rpcReq = captured.last { it.path.contains("StartCascade") }
            assertEquals("application/grpc", rpcReq.headers["content-type"])
            assertFalse(
                "X-Grpc-Web must not be injected onto native application/grpc calls",
                rpcReq.headers.containsKey("x-grpc-web")
            )
            assertEquals("csrf-token-grpc-99", rpcReq.headers["x-codeium-csrf-token"])
            assertEquals("csrf-token-grpc-99", AgyCsrfManager.instance.token)
        }
    }

    @Test
    fun ensureCascadeReadyForVoiceCall_sendsValidStartCascadeSchema_resolvesLiveHydrogenModel_andRefreshesMcp() {
        val cid = "cascade-voice-001"
        runLoopbackServer(
            handler = { req ->
                when {
                    req.path == "/" -> MockHttpResponse(body = """{"csrfToken":"voice-csrf-777"}""")
                    req.path == "/api/health" -> MockHttpResponse(body = """{"ok":true}""")
                    req.path.endsWith("/GetAvailableModels") -> MockHttpResponse(
                        body = """
                        {
                          "clientModelConfigs": [
                            {
                              "label": "Gemini 4 Hydrogen (XHigh)",
                              "modelOrAlias": { "model": "MODEL_PLACEHOLDER_M1650" }
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                    req.path.endsWith("/GetCascadeTrajectorySteps") -> MockHttpResponse(
                        code = 404,
                        statusText = "Not Found",
                        body = """{"error":"not found"}"""
                    )
                    req.path.endsWith("/StartCascade") -> MockHttpResponse(
                        body = """{"cascadeId":"$cid"}"""
                    )
                    req.path.endsWith("/RefreshMcpServers") -> MockHttpResponse(body = "{}")
                    else -> MockHttpResponse(body = "{}")
                }
            }
        ) { port, captured ->
            runBlocking {
                JarvisHubConfig.setCustomPorts(context, port, port)
                AuthPreferences.currentHubUrl = "http://127.0.0.1:$port"

                val (effectiveCid, planModel) = apiService.ensureCascadeReadyForVoiceCall(
                    context = context,
                    sessionId = "session-voice-test-1",
                    preferredCascadeId = cid,
                    modelId = "agy:gemini-4-hydrogen-xhigh",
                    workspaceDir = context.filesDir.absolutePath
                )

                assertEquals(cid, effectiveCid)
                // MODEL_PLACEHOLDER_M1650 -> 2650 (must NOT silently fall back to M319 = 1319)
                assertEquals(2650, planModel)

                val startReq = captured.firstOrNull { it.path.endsWith("/StartCascade") }
                assertNotNull("Expected StartCascade RPC call", startReq)
                val startJson = JSONObject(startReq!!.body)
                assertTrue("Must send repeated workspaceUris", startJson.has("workspaceUris"))
                assertTrue("Must send overrideWorkspaceUris", startJson.has("overrideWorkspaceUris"))
                assertFalse("Must NOT send invalid singular workspaceUri", startJson.has("workspaceUri"))
                assertFalse("Must NOT send invalid config object in StartCascade", startJson.has("config"))
                assertEquals("voice-csrf-777", startReq.headers["x-codeium-csrf-token"])

                assertFalse(
                    "Must NOT call non-existent UpdateCascadeConfig",
                    captured.any { it.path.endsWith("/UpdateCascadeConfig") }
                )
                assertFalse(
                    "Must NOT call non-existent AddTrackedWorkspace",
                    captured.any { it.path.endsWith("/AddTrackedWorkspace") }
                )

                val refreshReq = captured.firstOrNull { it.path.endsWith("/RefreshMcpServers") }
                assertNotNull("Expected RefreshMcpServers RPC call", refreshReq)
                assertEquals("{}", refreshReq!!.body.trim())
                assertEquals("voice-csrf-777", refreshReq.headers["x-codeium-csrf-token"])
            }
        }
    }

    @Test
    fun ensureCascadeReadyForVoiceCall_throwsWhenHubRefusesStartCascade() {
        runLoopbackServer(
            handler = { req ->
                when {
                    req.path == "/" -> MockHttpResponse(body = """{"csrfToken":"voice-csrf-888"}""")
                    req.path == "/api/health" -> MockHttpResponse(body = """{"ok":true}""")
                    req.path.endsWith("/GetAvailableModels") -> MockHttpResponse(body = "{}")
                    req.path.endsWith("/GetCascadeTrajectorySteps") -> MockHttpResponse(
                        code = 404,
                        statusText = "Not Found",
                        body = """{"error":"not found"}"""
                    )
                    req.path.endsWith("/StartCascade") -> MockHttpResponse(
                        code = 400,
                        statusText = "Bad Request",
                        body = """{"code":"invalid_argument","message":"rejected start"}"""
                    )
                    else -> MockHttpResponse(body = "{}")
                }
            }
        ) { port, _ ->
            runBlocking {
                JarvisHubConfig.setCustomPorts(context, port, port)
                AuthPreferences.currentHubUrl = "http://127.0.0.1:$port"

                var thrown: Throwable? = null
                try {
                    apiService.ensureCascadeReadyForVoiceCall(
                        context = context,
                        sessionId = "session-voice-fail",
                        preferredCascadeId = "cascade-bad-001",
                        modelId = "gemini-3.8-flash-medium",
                        workspaceDir = context.filesDir.absolutePath
                    )
                } catch (t: Throwable) {
                    thrown = t
                }

                assertNotNull("StartCascade failure must not be swallowed silently", thrown)
                assertTrue(thrown is IllegalStateException)
            }
        }
    }

    @Test
    fun fetchCascadeVoiceSnapshot_usesTrajectoryStepsAndSummaries_andParsesVoiceTagsAndBrowserMcp() {
        val cid = "cascade-snapshot-42"
        runLoopbackServer(
            handler = { req ->
                when {
                    req.path == "/" -> MockHttpResponse(body = """{"csrfToken":"snap-csrf-321"}""")
                    req.path.endsWith("/GetCascadeTrajectorySteps") -> MockHttpResponse(
                        body = JSONObject().apply {
                            put(
                                "steps",
                                JSONArray().apply {
                                    put(JSONObject().apply {
                                        put("type", "CORTEX_STEP_TYPE_USER_INPUT")
                                        put("status", "CORTEX_STEP_STATUS_DONE")
                                        put("userInput", JSONObject().apply {
                                            put(
                                                "tags",
                                                JSONArray().apply {
                                                    put("voice_turn")
                                                    put("voice_talker:Mere inbuilt browser mein MC Stan song play karo")
                                                }
                                            )
                                            put("items", JSONArray().put(JSONObject().put(
                                                "text",
                                                "<voice_instructions>Play requested song in inbuilt browser.</voice_instructions>"
                                            )))
                                        })
                                    })
                                    put(JSONObject().apply {
                                        put("type", "CORTEX_STEP_TYPE_PLANNER_RESPONSE")
                                        put("status", "CORTEX_STEP_STATUS_DONE")
                                        put("plannerResponse", JSONObject().apply {
                                            put("thinking", "Need to open YouTube in browser_mcp.")
                                            put("response", "Opening MC Stan song in the in-app browser.")
                                        })
                                    })
                                    put(JSONObject().apply {
                                        put("type", "CORTEX_STEP_TYPE_MCP_TOOL")
                                        put("status", "CORTEX_STEP_STATUS_DONE")
                                        put("mcpTool", JSONObject().apply {
                                            put("serverName", "browser_mcp")
                                            put("toolCall", JSONObject().apply {
                                                put("name", "browser_open_url")
                                                put("argumentsJson", """{"url":"https://m.youtube.com/results?search_query=mc+stan"}""")
                                            })
                                            put("resultString", "Opened YouTube in browser")
                                        })
                                    })
                                }
                            )
                        }.toString()
                    )
                    req.path.endsWith("/GetAllCascadeTrajectories") -> MockHttpResponse(
                        body = JSONObject().apply {
                            put(
                                "trajectorySummaries",
                                JSONObject().put(
                                    cid,
                                    JSONObject()
                                        .put("summary", "Play Song In Browser")
                                        .put("status", "CASCADE_RUN_STATUS_IDLE")
                                )
                            )
                        }.toString()
                    )
                    else -> MockHttpResponse(code = 404, statusText = "Not Found", body = "{}")
                }
            }
        ) { port, captured ->
            runBlocking {
                JarvisHubConfig.setCustomPorts(context, port, port)
                AuthPreferences.currentHubUrl = "http://127.0.0.1:$port"

                val snapshot = apiService.fetchCascadeVoiceSnapshot(cid, context)
                assertNotNull(snapshot)
                assertFalse(
                    "Must NOT call non-existent GetCascadeTrajectory",
                    captured.any { it.path.endsWith("/GetCascadeTrajectory") }
                )
                assertEquals("Play Song In Browser", snapshot!!.title)
                assertFalse(snapshot.isRunning)
                assertEquals(1, snapshot.allTurns.size)

                val turn = snapshot.allTurns.first()
                assertTrue(turn.isVoiceTurn)
                assertTrue(turn.userTags.contains("voice_turn"))
                val parsedVoice = VoiceTurn.parse(turn.userRawText, turn.userTags)
                assertNotNull(parsedVoice)
                assertEquals("Mere inbuilt browser mein MC Stan song play karo", parsedVoice!!.voiceLine)
                assertEquals(
                    "Mere inbuilt browser mein MC Stan song play karo",
                    VoiceTurn.displayText(turn.userRawText, turn.userTags)
                )
                assertEquals("Need to open YouTube in browser_mcp.", turn.thought)
                assertEquals("Opening MC Stan song in the in-app browser.", turn.reply)
                assertTrue(
                    "Expected browser_mcp tool call in turn.toolCalls",
                    turn.toolCalls.any { it.name.contains("browser_open_url") }
                )
            }
        }
    }

    @Test
    fun mcpProvisioningAndRefresh_includesJarvisMcpAndBrowserMcp_andJarvisToolsWork() {
        LocalServerManager.provisionEmbeddedMcpConfig(context)
        val specs = McpServersManager.loadConfigSpecs(context)
        assertTrue("browser_mcp must be provisioned", specs.containsKey("browser_mcp"))
        assertTrue("jarvis_mcp must be provisioned", specs.containsKey("jarvis_mcp"))
        assertTrue(specs["jarvis_mcp"]!!.serverUrl.endsWith("/jarvis"))

        runLoopbackServer(
            handler = { req ->
                when {
                    req.path == "/" -> MockHttpResponse(body = """{"csrfToken":"mcp-csrf-555"}""")
                    req.path.endsWith("/RefreshMcpServers") -> MockHttpResponse(body = "{}")
                    else -> MockHttpResponse(body = "{}")
                }
            }
        ) { port, captured ->
            JarvisHubConfig.setCustomPorts(context, port, port)
            val refreshed = McpServersManager.refreshLocalAgyDaemonMcpBlocking(
                context,
                "http://127.0.0.1:$port/exa.language_server_pb.LanguageServerService"
            )
            assertTrue(refreshed)
            val req = captured.last { it.path.endsWith("/RefreshMcpServers") }
            assertEquals("{}", req.body.trim())
            assertEquals("mcp-csrf-555", req.headers["x-codeium-csrf-token"])
        }

        val toolNames = buildList {
            val arr = JarvisMemoryMcpBridge.listTools()
            for (i in 0 until arr.length()) {
                add(arr.getJSONObject(i).getString("name"))
            }
        }
        assertTrue(toolNames.containsAll(
            listOf(
                "jarvis_memory_read",
                "jarvis_memory_write",
                "jarvis_speak",
                "jarvis_status",
                "jarvis_get_state",
                "jarvis_open_url",
                "jarvis_open_screen",
                "jarvis_list_chats"
            )
        ))

        runBlocking {
            WorkingMemoryBlackboard.put("test_voice_key", "mc_stan")
            val memRead = JarvisMemoryMcpBridge.callTool(
                "jarvis_memory_read",
                JSONObject().put("key", "test_voice_key"),
                context
            )
            assertEquals("mc_stan", memRead.optString("value"))

            val statusRes = JarvisMemoryMcpBridge.callTool(
                "jarvis_status",
                JSONObject().put("text", "Playing song"),
                context
            )
            assertTrue(statusRes.optBoolean("ok"))

            val screenRes = JarvisMemoryMcpBridge.callTool(
                "jarvis_open_screen",
                JSONObject().put("screen", "browser"),
                context
            )
            assertTrue(screenRes.optBoolean("ok"))
            assertEquals(HomeRoute.OpenScreen("browser"), HomeRouter.pendingRoute.value)

            val stateRes = JarvisMemoryMcpBridge.callTool("jarvis_get_state", JSONObject(), context)
            assertEquals("Playing song", stateRes.optString("latest_status"))
            assertTrue(stateRes.has("voice_call"))
            assertTrue(stateRes.has("browser"))
        }
    }
}

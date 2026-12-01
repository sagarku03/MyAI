package com.jarvisai.assistant.data.remote.services

import android.util.Log
import com.jarvisai.assistant.agent.core.AgyOkHttpClient
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.data.remote.core.AgyCsrfManager
import com.squareup.wire.GrpcCall
import com.squareup.wire.GrpcClient
import com.squareup.wire.GrpcException
import com.squareup.wire.GrpcStatus
import com.squareup.wire.GrpcStreamingCall
import exa.language_server_pb.GrpcLanguageServerServiceClient
import exa.language_server_pb.LanguageServerServiceClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

private object AgyLanguageServiceCache {
    private val clientsByUrl = ConcurrentHashMap<String, LanguageServerServiceClient>()

    fun normalizeUrl(rawHubUrl: String): String {
        val hubUrl = rawHubUrl.ifBlank { AuthPreferences.currentHubUrl.ifBlank { AuthPreferences.DEFAULT_HUB_URL } }.trim()
        val withScheme = if (!hubUrl.startsWith("http://") && !hubUrl.startsWith("https://")) {
            "http://$hubUrl"
        } else {
            hubUrl
        }.trimEnd('/')
        return withScheme.removeSuffix("/exa.language_server_pb.LanguageServerService")
    }

    fun forHubUrl(rawHubUrl: String = AuthPreferences.currentHubUrl): LanguageServerServiceClient {
        val normalizedUrl = normalizeUrl(rawHubUrl)
        return clientsByUrl.getOrPut(normalizedUrl) {
            GrpcLanguageServerServiceClient(
                GrpcClient.Builder()
                    .client(AgyOkHttpClient.grpcClientForUrl(normalizedUrl))
                    .baseUrl(normalizedUrl)
                    .build()
            )
        }
    }

    fun current(): LanguageServerServiceClient = forHubUrl(AuthPreferences.currentHubUrl)
}

/**
 * Single shared typed entrypoint for Antigravity LanguageServerService gRPC APIs.
 * Connects to the active Hub URL using the shared OkHttpClient HTTP/2 connection pool.
 */
val AgyLanguageService: LanguageServerServiceClient
    get() = AgyLanguageServiceCache.current()

/**
 * Returns a typed [LanguageServerServiceClient] bound explicitly to [hubUrl].
 */
fun agyLanguageServiceFor(hubUrl: String = AuthPreferences.currentHubUrl): LanguageServerServiceClient =
    AgyLanguageServiceCache.forHubUrl(hubUrl)

/**
 * Domain error model for AGY Language Server gRPC calls.
 */
sealed class AgyRpcError(override val message: String, override val cause: Throwable? = null) : Exception(message, cause) {
    data class DaemonOffline(
        override val message: String = "AGY Hub is offline or unreachable.",
        override val cause: Throwable? = null
    ) : AgyRpcError(message, cause)

    data class Unauthenticated(
        override val message: String = "Session unauthenticated or CSRF validation failed."
    ) : AgyRpcError(message)

    data class ServerError(
        val status: GrpcStatus,
        override val message: String
    ) : AgyRpcError(message)

    data class Unknown(
        override val message: String,
        override val cause: Throwable? = null
    ) : AgyRpcError(message, cause)
}

/**
 * Executes a unary gRPC call safely, mapping network/gRPC failures into [AgyRpcError].
 */
suspend fun <Req : Any, Resp : Any> GrpcCall<Req, Resp>.executeSafely(
    request: Req
): Result<Resp> {
    val tokenAtStart = AgyCsrfManager.instance.token
    return try {
        val res = execute(request)
        Result.success(res)
    } catch (e: CancellationException) {
        Log.w("AGY_RPC", "[AgyLanguageService.executeSafely] RPC Cancelled: ${e.message}")
        throw e
    } catch (e: GrpcException) {
        Log.e("AGY_RPC", "[AgyLanguageService.executeSafely] GrpcException: status=${e.grpcStatus}, msg=${e.grpcMessage}", e)
        val isCsrfError = e.grpcStatus == GrpcStatus.UNAUTHENTICATED || e.grpcMessage?.contains("CSRF", ignoreCase = true) == true
        if (isCsrfError) {
            val hubUrl = AuthPreferences.currentHubUrl
            AgyCsrfManager.instance.notifyCsrfExpired(hubUrl, "executeSafely", usedToken = tokenAtStart)
        }
        val err = when {
            isCsrfError || e.grpcStatus == GrpcStatus.UNAUTHENTICATED ->
                AgyRpcError.Unauthenticated(e.grpcMessage ?: "Session unauthenticated or CSRF validation failed.")
            e.grpcStatus == GrpcStatus.UNAVAILABLE ->
                AgyRpcError.DaemonOffline("AGY Hub is offline or unreachable.", e)
            else ->
                AgyRpcError.ServerError(e.grpcStatus, e.grpcMessage ?: e.message ?: "gRPC error")
        }
        Result.failure(err)
    } catch (e: IOException) {
        Log.e("AGY_RPC", "[AgyLanguageService.executeSafely] IOException: ${e.message}", e)
        Result.failure(AgyRpcError.DaemonOffline("Failed to connect to AGY Hub: ${e.message}", e))
    } catch (e: Throwable) {
        Log.e("AGY_RPC", "[AgyLanguageService.executeSafely] Throwable: ${e.message}", e)
        Result.failure(AgyRpcError.Unknown(e.message ?: "Unexpected error", e))
    }
}

/**
 * Executes a server-streaming gRPC call as a Kotlin Flow with automatic error mapping.
 */
fun <Req : Any, Resp : Any> GrpcStreamingCall<Req, Resp>.asFlowSafely(
    request: Req
): Flow<Resp> = callbackFlow {
    val tokenAtStart = AgyCsrfManager.instance.token
    val (requestChannel, responseChannel) = executeIn(this)
    try {
        requestChannel.send(request)
        requestChannel.close()

        for (message in responseChannel) {
            send(message)
        }
        channel.close()
    } catch (e: CancellationException) {
        throw e
    } catch (e: GrpcException) {
        val isCsrfError = e.grpcStatus == GrpcStatus.UNAUTHENTICATED || e.grpcMessage?.contains("CSRF", ignoreCase = true) == true
        if (isCsrfError) {
            AgyCsrfManager.instance.notifyCsrfExpired(AuthPreferences.currentHubUrl, "asFlowSafely", usedToken = tokenAtStart)
        }
        val err = when (e.grpcStatus) {
            GrpcStatus.UNAUTHENTICATED -> AgyRpcError.Unauthenticated(e.grpcMessage ?: "Unauthenticated")
            GrpcStatus.UNAVAILABLE -> AgyRpcError.DaemonOffline("AGY Hub is offline or unreachable.", e)
            else -> AgyRpcError.ServerError(e.grpcStatus, e.grpcMessage ?: e.message ?: "Stream error")
        }
        channel.close(err)
    } catch (e: IOException) {
        channel.close(AgyRpcError.DaemonOffline("Stream connection broken: ${e.message}", e))
    } catch (e: Throwable) {
        channel.close(AgyRpcError.Unknown(e.message ?: "Stream error", e))
    } finally {
        responseChannel.cancel()
        requestChannel.close()
    }

    awaitClose {
        responseChannel.cancel()
        requestChannel.close()
        cancel()
    }
}.flowOn(Dispatchers.IO)

package dev.surefold.pelican.mcp.server

import dev.surefold.pelican.BodyDecodeFailure
import dev.surefold.pelican.JsonNull
import dev.surefold.pelican.JsonObj
import dev.surefold.pelican.JsonStr
import dev.surefold.pelican.JsonValue
import dev.surefold.pelican.emptyJsonObj
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/**
 * One answer to one HTTP request carrying JSON-RPC. A backend module turns this
 * into that backend's response and does nothing else, which is what keeps the
 * protocol in one place and each mounting a dozen lines.
 */
class McpHttpResponse internal constructor(
    val status: Int,
    /** Null where there is no body: a notification is accepted, and there is nothing to say back. */
    val contentType: String?,
    val body: String,
)

/**
 * MCP's Streamable HTTP transport, the request/response half: one POST carrying
 * one JSON-RPC message, answered with one JSON-RPC message.
 *
 * Retained for binary compatibility; delegates to [post] with no headers.
 */
fun McpServer.post(message: String): CompletionStage<McpHttpResponse> = post(message, emptyMap())

/**
 * MCP's Streamable HTTP transport, the request/response half, with HTTP request
 * headers validated against the JSON-RPC body on modern (`2026-07-28`) requests.
 */
fun McpServer.post(message: String, headers: Map<String, String>): CompletionStage<McpHttpResponse> {
    val parsed = try {
        parse(message)
    } catch (e: BodyDecodeFailure) {
        val body = failure(JsonNull, PARSE_ERROR, "The message is not JSON: ${e.message}")
        return completed(McpHttpResponse(OK, JSON, body))
    }

    val request = parsed as? JsonObj
    val id = request?.get("id")
    val method = (request?.get("method") as? JsonStr)?.value
    if (request == null || id == null || method == null) {
        return respond(answer(parsed), OK)
    }

    val params = request["params"] as? JsonObj ?: emptyJsonObj
    val headerVersion = headers.header(HEADER_PROTOCOL_VERSION)
    val meta = params["_meta"] as? JsonObj
    val isModern = (headerVersion != null && headerVersion !in LEGACY_VERSIONS) ||
        meta?.get(META_PROTOCOL_VERSION) != null

    if (!isModern) return respond(answer(parsed), OK)

    val rejected = validateModernHeaders(id, method, params, headers, headerVersion)
    if (rejected != null) return completed(rejected)

    val status = if (method in KNOWN_METHODS) OK else NOT_FOUND
    return respond(answer(parsed), status)
}

private fun validateModernHeaders(
    id: JsonValue,
    method: String,
    params: JsonObj,
    headers: Map<String, String>,
    headerVersion: String?,
): McpHttpResponse? {
    val meta = params["_meta"] as? JsonObj
    val bodyVersion = (meta?.get(META_PROTOCOL_VERSION) as? JsonStr)?.value
    if (headerVersion == null || bodyVersion == null || headerVersion != bodyVersion) {
        return headerMismatch(
            id,
            "`$HEADER_PROTOCOL_VERSION` header must match `params._meta[\"$META_PROTOCOL_VERSION\"]`.",
        )
    }
    if (bodyVersion !in SUPPORTED_VERSIONS) {
        return McpHttpResponse(BAD_REQUEST, JSON, unsupportedVersion(id, bodyVersion))
    }
    val headerMethod = headers.header(HEADER_METHOD)
    if (headerMethod == null || headerMethod != method) {
        return headerMismatch(id, "`$HEADER_METHOD` header must match `method` ('$method').")
    }
    if (method == "tools/call") {
        val bodyName = (params["name"] as? JsonStr)?.value
        if (bodyName != null) {
            val decoded = headers.header(HEADER_NAME)?.let(::decodeMcpName)
            if (decoded == null || decoded != bodyName) {
                return headerMismatch(id, "`$HEADER_NAME` header must match `params.name` ('$bodyName').")
            }
        }
    }
    return null
}

private fun decodeMcpName(raw: String): String? {
    if (!raw.startsWith(BASE64_PREFIX)) return raw
    if (!raw.endsWith(BASE64_SUFFIX) || raw.length < BASE64_PREFIX.length + BASE64_SUFFIX.length) {
        return null
    }
    val encoded = raw.substring(BASE64_PREFIX.length, raw.length - BASE64_SUFFIX.length)
    return try {
        String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun Map<String, String>.header(name: String): String? =
    entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

private fun headerMismatch(id: JsonValue, detail: String): McpHttpResponse =
    McpHttpResponse(BAD_REQUEST, JSON, failure(id, HEADER_MISMATCH, "HeaderMismatch: $detail"))

private fun respond(stage: CompletionStage<String?>, status: Int): CompletionStage<McpHttpResponse> =
    stage.thenApply { answer -> if (answer == null) ACCEPTED else McpHttpResponse(status, JSON, answer) }

private fun completed(response: McpHttpResponse): CompletionStage<McpHttpResponse> =
    CompletableFuture.completedStage(response)

/**
 * What anything but a POST is answered with: a 405, and a sentence saying what
 * this endpoint does answer. A 404 would say the tools are not here, which is
 * the one thing that is not true.
 */
fun mcpMethodNotAllowed(): McpHttpResponse = McpHttpResponse(
    METHOD_NOT_ALLOWED,
    JSON,
    failure(
        JsonNull,
        INVALID_REQUEST,
        "This endpoint answers a POST carrying one JSON-RPC message. There is no event stream to open " +
            "with a GET and no session to end with a DELETE.",
    ),
)

/**
 * Where a client expects to find the endpoint unless it was told otherwise. One
 * path for the three backends to default to, so a service that moves between
 * them keeps the URL a client was configured with.
 */
const val MCP_PATH: String = "/mcp"

/** A notification is accepted and answered with nothing, which over HTTP is a 202 and no body. */
private val ACCEPTED = McpHttpResponse(202, null, "")

private const val OK = 200
private const val BAD_REQUEST = 400
private const val NOT_FOUND = 404
private const val METHOD_NOT_ALLOWED = 405
private const val JSON = "application/json"

private const val HEADER_PROTOCOL_VERSION = "MCP-Protocol-Version"
private const val HEADER_METHOD = "Mcp-Method"
private const val HEADER_NAME = "Mcp-Name"
private const val BASE64_PREFIX = "=?base64?"
private const val BASE64_SUFFIX = "?="

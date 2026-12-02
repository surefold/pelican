package dev.surefold.pelican.mcp.server

import dev.surefold.pelican.Api
import dev.surefold.pelican.JsonArr
import dev.surefold.pelican.JsonNum
import dev.surefold.pelican.JsonObj
import dev.surefold.pelican.JsonStr
import dev.surefold.pelican.ServerEndpoint
import dev.surefold.pelican.api
import dev.surefold.pelican.endpoint
import dev.surefold.pelican.jackson.JacksonCodecs
import dev.surefold.pelican.parseJson
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.concurrent.CompletableFuture

/**
 * The request/response half of Streamable HTTP, decided here rather than three
 * times over: what a backend module mounts is a status, a content type and a
 * body.
 */
class HttpTest {

    data class Order(val id: Long, val item: String)

    private val orders = endpoint {
        get("orders")
        operationId = "orders"
        json<Order>()
    }

    private fun service(): Api = api(
        endpoints = listOf(ServerEndpoint(orders) { _ -> CompletableFuture.completedStage(Order(1, "a-widget")) }),
        codecs = JacksonCodecs,
    ) { title = "Orders" }

    private fun post(message: String): McpHttpResponse =
        service().mcpServer().post(message).toCompletableFuture().join()

    private fun post(message: String, headers: Map<String, String>): McpHttpResponse =
        service().mcpServer().post(message, headers).toCompletableFuture().join()

    @Test
    fun `a request is answered with the message, as JSON`() {
        val answer = post("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")

        answer.status shouldBe 200
        answer.contentType shouldBe "application/json"
        ((parseJson(answer.body) as JsonObj)["result"] as JsonObj)["tools"].toString() shouldContain "orders"
    }

    @Test
    fun `a notification is accepted, and there is nothing to send back`() {
        val answer = post("""{"jsonrpc":"2.0","method":"notifications/initialized"}""")

        withClue("a 200 with an empty body is a message the client would try to parse") {
            answer.status shouldBe 202
        }
        answer.contentType.shouldBeNull()
        answer.body shouldBe ""
    }

    @Test
    fun `anything but a POST is told what this endpoint answers`() {
        val answer = mcpMethodNotAllowed()

        answer.status shouldBe 405
        val error = (parseJson(answer.body) as JsonObj)["error"] as JsonObj
        withClue("a 404 would say the tools are not here, which is the one thing that is not true") {
            (error["message"] as JsonStr).value shouldContain "POST"
        }
    }

    @Test
    fun `a message that is not JSON is still an answer rather than a dropped connection`() {
        val answer = post("{not json")

        answer.status shouldBe 200
        ((parseJson(answer.body) as JsonObj)["error"] as JsonObj)["code"].toString() shouldContain "-32700"
    }

    /**
     * The message is well-formed JSON and refused for its depth, so what is
     * being asked is whether the reader has a bound at all. An unbounded
     * recursive descent answers this by unwinding the stack past the handler:
     * `handle` runs inside the directive that mounts it, so nothing between
     * here and the socket catches an `Error`.
     */
    @Test
    fun `a message nested past any reasonable depth is refused rather than unwinding the stack`() {
        val answer = post("[".repeat(DEEPER_THAN_ANY_DOCUMENT) + "]".repeat(DEEPER_THAN_ANY_DOCUMENT))

        answer.status shouldBe 200
        ((parseJson(answer.body) as JsonObj)["error"] as JsonObj)["code"].toString() shouldContain "-32700"
    }

    @Test
    fun `valid modern requests with matching case-insensitive headers succeed`() {
        val meta = """"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}"""

        val discover = post(
            """{"jsonrpc":"2.0","id":1,"method":"server/discover","params":{$meta}}""",
            mapOf("mcp-protocol-version" to "2026-07-28", "mcp-method" to "server/discover"),
        )
        discover.status shouldBe 200
        ((parseJson(discover.body) as JsonObj)["result"] as JsonObj)["resultType"] shouldBe JsonStr("complete")

        val call = post(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"orders","arguments":{},$meta}}""",
            mapOf("MCP-Protocol-Version" to "2026-07-28", "Mcp-Method" to "tools/call", "Mcp-Name" to "orders"),
        )
        call.status shouldBe 200
        ((parseJson(call.body) as JsonObj)["result"] as JsonObj)["resultType"] shouldBe JsonStr("complete")
    }

    @Test
    fun `Mcp-Name decodes base64 sentinels and rejects malformed ones`() {
        val meta = """"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}"""
        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"orders","arguments":{},$meta}}"""
        val encoded = Base64.getEncoder().encodeToString("orders".toByteArray(Charsets.UTF_8))

        val ok = post(
            body,
            mapOf(
                "MCP-Protocol-Version" to "2026-07-28",
                "Mcp-Method" to "tools/call",
                "Mcp-Name" to "=?base64?$encoded?=",
            ),
        )
        ok.status shouldBe 200

        val malformed = post(
            body,
            mapOf(
                "MCP-Protocol-Version" to "2026-07-28",
                "Mcp-Method" to "tools/call",
                "Mcp-Name" to "=?base64?!!!bad?=",
            ),
        )
        malformed.status shouldBe 400
        ((parseJson(malformed.body) as JsonObj)["error"] as JsonObj)["code"] shouldBe JsonNum(-32020)
    }

    @Test
    fun `missing or mismatched modern headers return 400 and -32020`() {
        val meta = """"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}"""
        val listBody = """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{$meta}}"""
        val callBody = """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"orders",$meta}}"""

        val cases = listOf(
            // Missing headers for modern body
            listBody to emptyMap(),
            // Wrong Mcp-Method
            listBody to mapOf("MCP-Protocol-Version" to "2026-07-28", "Mcp-Method" to "tools/call"),
            // Missing Mcp-Method
            listBody to mapOf("MCP-Protocol-Version" to "2026-07-28"),
            // Missing Mcp-Name on tools/call
            callBody to mapOf("MCP-Protocol-Version" to "2026-07-28", "Mcp-Method" to "tools/call"),
            // Wrong Mcp-Name on tools/call
            callBody to mapOf(
                "MCP-Protocol-Version" to "2026-07-28",
                "Mcp-Method" to "tools/call",
                "Mcp-Name" to "other",
            ),
            // Modern header without body _meta
            """{"jsonrpc":"2.0","id":3,"method":"tools/list"}""" to mapOf(
                "MCP-Protocol-Version" to "2026-07-28",
                "Mcp-Method" to "tools/list",
            ),
        )

        for ((body, headers) in cases) {
            val res = post(body, headers)
            withClue("$headers -> ${res.body}") {
                res.status shouldBe 400
                ((parseJson(res.body) as JsonObj)["error"] as JsonObj)["code"] shouldBe JsonNum(-32020)
            }
        }
    }

    @Test
    fun `unsupported modern protocol version returns 400 and -32022`() {
        val meta = """"_meta":{"io.modelcontextprotocol/protocolVersion":"2099-01-01"}"""
        val res = post(
            """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{$meta}}""",
            mapOf("MCP-Protocol-Version" to "2099-01-01", "Mcp-Method" to "tools/list"),
        )

        res.status shouldBe 400
        val error = (parseJson(res.body) as JsonObj)["error"] as JsonObj
        error["code"] shouldBe JsonNum(-32022)
        val data = error["data"] as JsonObj
        (data["supported"] as JsonArr).items shouldContainExactly
            listOf(JsonStr("2026-07-28"), JsonStr("2025-11-25"), JsonStr("2025-06-18"))
        data["requested"] shouldBe JsonStr("2099-01-01")
    }

    @Test
    fun `unknown method in modern mode returns 404 and -32601`() {
        val meta = """"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}"""
        val res = post(
            """{"jsonrpc":"2.0","id":1,"method":"resources/list","params":{$meta}}""",
            mapOf("MCP-Protocol-Version" to "2026-07-28", "Mcp-Method" to "resources/list"),
        )

        res.status shouldBe 404
        ((parseJson(res.body) as JsonObj)["error"] as JsonObj)["code"] shouldBe JsonNum(METHOD_NOT_FOUND)
    }

    @Test
    fun `legacy request with legacy MCP-Protocol-Version header falls back to legacy handling`() {
        val res = post(
            """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""",
            mapOf("MCP-Protocol-Version" to "2025-11-25"),
        )

        res.status shouldBe 200
        val result = (parseJson(res.body) as JsonObj)["result"] as JsonObj
        result["resultType"].shouldBeNull()
    }

    private companion object {
        /** Deep enough that a reader without a bound cannot survive it. */
        const val DEEPER_THAN_ANY_DOCUMENT = 10_000
    }
}

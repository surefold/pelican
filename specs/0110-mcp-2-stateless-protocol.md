# 0110 — MCP 2.0 (2026-07-28) stateless protocol

## Problem

`pelican-mcp-server` speaks MCP `2025-11-25` and `2025-06-18`. The `2026-07-28`
revision ("MCP 2.0") retired the `initialize` handshake and sessions in favour
of per-request `_meta`, a required `server/discover` RPC, `resultType` and
caching hints on results, and mirrored HTTP routing headers (`MCP-Protocol-Version`,
`Mcp-Method`, `Mcp-Name`). A modern-only MCP 2.0 client talking to a Pelican
service today fails on `server/discover` (`-32601`), misses `resultType` /
`ttlMs` / `cacheScope`, and gets no header-body validation.

## Not doing

- No `subscriptions/listen`, SSE response streams, or `listChanged: true`:
  Pelican's tool list is fixed at startup and tool calls have a single result.
- No Multi Round-Trip Requests (`input_required`), `io.modelcontextprotocol/tasks`,
  resources, prompts, or deprecated features (roots, sampling, logging, HTTP+SSE).
- No `x-mcp-header` / `Mcp-Param-*` custom header mirroring.
- No OAuth 2.1 / CIMD authorization server changes or `Origin` header check in
  `pelican-mcp-server`; existing Pelican HTTP/CORS/auth filters stand.

## Shape

`McpServer` becomes **dual-era** (stateless for `2026-07-28`, while continuing
to answer `initialize`, `ping`, and legacy `tools/list` / `tools/call` for
`2025-11-25` and `2025-06-18`):

- **Protocol version constant:** update `MCP_PROTOCOL_VERSION` in place to
  `"2026-07-28"`. Supported versions: `["2026-07-28", "2025-11-25", "2025-06-18"]`.
- **Era selection per request:** a request carrying
  `params._meta["io.modelcontextprotocol/protocolVersion"]` is handled as modern;
  requests without it (or `initialize` / `ping`) follow legacy semantics.
- **Version negotiation:** an unsupported modern version returns JSON-RPC error
  `-32022` (`UnsupportedProtocolVersion`) with
  `data: { "supported": ["2026-07-28", "2025-11-25", "2025-06-18"], "requested": "<asked>" }`
  (and HTTP `400 Bad Request`).
- **`server/discover`:** returns `resultType: "complete"`, `supportedVersions`,
  `capabilities: { "tools": { "listChanged": false } }`, `ttlMs`, `cacheScope`,
  and `_meta["io.modelcontextprotocol/serverInfo"]` (`name = api.title`,
  `version = api.version`).
- **Modern results:** `tools/list` and `tools/call` include
  `resultType: "complete"` and `_meta["io.modelcontextprotocol/serverInfo"]`;
  `tools/list` also includes `ttlMs` and `cacheScope`.
- **Caching defaults:** `McpOptions` exposes configurable `ttlMs` (default
  `3_600_000L`, 1 hour, must be `>= 0`) and `cacheScope` (default `"public"`,
  `"public"` or `"private"`), applied to `server/discover` and `tools/list`.
- **Streamable HTTP headers:** add `McpServer.post(message: String, headers: Map<String, String>)`
  while keeping the existing 1-arg `post(message)` overload for binary compatibility.
  On modern HTTP requests (header `MCP-Protocol-Version` present with a modern
  version, or body carrying modern `_meta`), validate case-insensitively:
  - `MCP-Protocol-Version` matches `params._meta["io.modelcontextprotocol/protocolVersion"]`
  - `Mcp-Method` matches `method`
  - `Mcp-Name` matches `params.name` on `tools/call`, decoding `=?base64?...?=`
    sentinels (UTF-8) before comparison
  Return HTTP `400` + JSON-RPC `-32020` (`HeaderMismatch`) on missing, malformed,
  or mismatched headers; HTTP `400` + `-32022` on unsupported protocol version;
  HTTP `404` + `-32601` (`Method not found`) on unknown methods in modern mode.
  `DELETE` on `/mcp` returns `405 Method Not Allowed`, matching `GET`.

## Why this shape

Dual-era support keeps existing `2025-11-25` clients working with zero migration
friction while letting `2026-07-28` clients skip `initialize` and cache
discovery/tool lists. Putting header validation in `pelican-mcp-server`'s
`Http.kt` keeps `pelican-jetty-mcp` and `pelican-pekko-mcp` as thin adapters
that forward request headers and route `DELETE` to `mcpMethodNotAllowed()`.

## Stack

- [ ] **`spec-0110-modern-protocol`** — `2026-07-28` era detection,
      `server/discover`, `resultType`, `_meta.serverInfo`, `ttlMs`/`cacheScope`
      (with `McpOptions` config), and `-32022` `UnsupportedProtocolVersion` in
      `pelican-mcp` / `pelican-mcp-server` (`Protocol.kt`).
      Done when: `ProtocolTest` and `StdioTest` pass for both modern (`2026-07-28`)
      and legacy (`2025-11-25`, `2025-06-18`) flows.
- [ ] **`spec-0110-http-headers`** — `McpServer.post(message, headers)` with
      `MCP-Protocol-Version`, `Mcp-Method`, `Mcp-Name` (including `=?base64?...?=`
      decoding), `400`/`-32020`, `400`/`-32022`, and `404`/`-32601` in `Http.kt`.
      Done when: `HttpTest` covers valid modern requests, header mismatches,
      base64 names, unsupported versions, unknown methods, and legacy fallback.
- [ ] **`spec-0110-backends-and-docs`** — forward headers and handle `DELETE`
      in `pelican-jetty-mcp` and `pelican-pekko-mcp`, update `.api` dumps,
      `McpOverHttpTest`, `McpServedAsPekkoServesTest`, and `docs/mcp.md`.
      Done when: `./gradlew build` is green across both backends.

## Acceptance

```bash
./gradlew :pelican-mcp:check :pelican-mcp-server:check :pelican-jetty-mcp:check :pelican-pekko-mcp:check :example:test
```

## Open questions

Answered:

1. **Default `ttlMs` and `cacheScope`:** `ttlMs = 3_600_000L` (1 hour) and
   `cacheScope = "public"`, overridable via `McpOptions`.
2. **`Origin` header check (DNS rebinding):** left to Pelican's existing
   HTTP/CORS layer.
3. **`MCP_PROTOCOL_VERSION` and `post` compatibility:** update
   `MCP_PROTOCOL_VERSION` in place to `"2026-07-28"` and add the 2-arg
   `post(message, headers)` overload while keeping 1-arg `post(message)`.

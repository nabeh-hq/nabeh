#!/usr/bin/env python3
"""Call a running Nabeh MCP server and check ask, schema tools, and run-sql.

Start the server first (leaves the chat demo on 8080 untouched):

  ./mvnw -pl nabeh-demo -Pmcp -am spring-boot:run \\
    -Dspring-boot.run.arguments="--server.port=8081 --server.address=127.0.0.1 --spring.ai.mcp.server.protocol=STREAMABLE"

Then:

  python3 nabeh-mcp/scripts/test-mcp.py
  python3 nabeh-mcp/scripts/test-mcp.py --url http://127.0.0.1:8081

Against the bundled nabeh-server (HTTP Basic on /mcp):

  python3 nabeh-mcp/scripts/test-mcp.py --url http://127.0.0.1:8080 \\
    --username admin --password 'your-password'
"""

from __future__ import annotations

import argparse
import base64
import json
import sys
import urllib.error
import urllib.request

PROTOCOL = "2025-03-26"
AUTH_HEADER: str | None = None


class Failure(Exception):
    pass


def post(url: str, payload: dict, session: str | None, timeout: int) -> tuple[str | None, list[dict]]:
    data = json.dumps(payload).encode()
    headers = {
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream",
        "MCP-Protocol-Version": PROTOCOL,
    }
    if session:
        headers["Mcp-Session-Id"] = session
    if AUTH_HEADER:
        headers["Authorization"] = AUTH_HEADER
    request = urllib.request.Request(url, data=data, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            body = response.read().decode()
            content_type = response.headers.get("Content-Type", "")
            session_id = response.headers.get("Mcp-Session-Id")
    except urllib.error.HTTPError as error:
        body = error.read().decode(errors="replace")
        raise Failure(f"HTTP {error.code} for {payload.get('method')}: {body[:800]}") from error
    if not body.strip():
        return session_id, []
    return session_id, decode(body, content_type)


def decode(body: str, content_type: str) -> list[dict]:
    messages: list[dict] = []
    if "text/event-stream" in content_type:
        data_lines: list[str] = []
        for line in body.splitlines():
            if line.startswith("data:"):
                data_lines.append(line[5:].strip())
            elif line == "" and data_lines:
                messages.append(json.loads("\n".join(data_lines)))
                data_lines = []
        if data_lines:
            messages.append(json.loads("\n".join(data_lines)))
    else:
        parsed = json.loads(body)
        messages.append(parsed if isinstance(parsed, dict) else {"raw": parsed})
    if not messages:
        raise Failure(f"empty MCP response: {body[:400]}")
    return messages


def result_of(messages: list[dict], what: str) -> dict:
    for message in messages:
        if "error" in message and message["error"]:
            raise Failure(f"{what} failed: {json.dumps(message['error'])[:800]}")
        if "result" in message:
            return message["result"]
    raise Failure(f"{what} returned no result: {json.dumps(messages)[:800]}")


def tool_text(result: dict) -> str:
    chunks: list[str] = []
    for block in result.get("content") or []:
        if isinstance(block, dict) and block.get("text"):
            chunks.append(block["text"])
    structured = result.get("structuredContent")
    if structured is not None:
        chunks.append(json.dumps(structured))
    return "\n".join(chunks)


def tool_payload(result: dict) -> str:
    if result.get("isError"):
        raise Failure(f"tool error: {json.dumps(result)[:800]}")
    text = tool_text(result)
    if not text:
        raise Failure(f"tool returned no content: {json.dumps(result)[:800]}")
    return text


def tool_error(result: dict) -> str:
    if not result.get("isError"):
        raise Failure(f"expected a tool error, got: {json.dumps(result)[:800]}")
    text = tool_text(result)
    if not text:
        raise Failure(f"tool error had no envelope: {json.dumps(result)[:800]}")
    return text


def expect(text: str, needle: str, label: str) -> None:
    if needle not in text and needle not in text.replace(" ", ""):
        raise Failure(f"{label}: expected {needle!r} in {text[:500]}")


def reject(text: str, needle: str, label: str) -> None:
    if needle in text or needle in text.replace(" ", ""):
        raise Failure(f"{label}: {needle!r} must not appear in {text[:500]}")


def main() -> int:
    global AUTH_HEADER
    parser = argparse.ArgumentParser(description="Exercise a running Nabeh MCP server")
    parser.add_argument("--url", default="http://127.0.0.1:8081", help="Server origin, no path")
    parser.add_argument("--username", help="HTTP Basic username (nabeh-server /mcp)")
    parser.add_argument("--password", default="", help="HTTP Basic password")
    parser.add_argument("--ask-timeout", type=int, default=180, help="Seconds to wait for ask")
    args = parser.parse_args()
    if args.username is not None:
        token = base64.b64encode(f"{args.username}:{args.password}".encode()).decode()
        AUTH_HEADER = f"Basic {token}"
    endpoint = args.url.rstrip("/") + "/mcp"
    session: str | None = None

    init_session, init_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 1,
        "method": "initialize",
        "params": {
            "protocolVersion": PROTOCOL,
            "capabilities": {},
            "clientInfo": {"name": "nabeh-mcp-test", "version": "0.1"},
        },
    }, None, 30)
    session = init_session or session
    init = result_of(init_messages, "initialize")
    print(f"initialize ok server={init.get('serverInfo')} session={session}")

    post(endpoint, {"jsonrpc": "2.0", "method": "notifications/initialized"}, session, 30)

    _, listed = post(endpoint, {"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}}, session, 30)
    tools = [tool.get("name") for tool in result_of(listed, "tools/list").get("tools", [])]
    print(f"tools: {tools}")
    expected_tools = {"ask", "explain-schema", "get-schema", "search-schema", "run-sql"}
    missing = expected_tools.difference(tools)
    if missing:
        raise Failure(f"missing tools: {sorted(missing)}")

    _, index_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 3,
        "method": "tools/call",
        "params": {"name": "explain-schema", "arguments": {}},
    }, session, 30)
    index = tool_payload(result_of(index_messages, "explain-schema index"))
    expect(index, "invoices", "schema index")
    expect(index, "customers", "schema index")
    expect(index, "freight_revenue", "schema index")
    reject(index, "password_hash", "schema index")
    reject(index, "national_id", "schema index")
    reject(index, "SELECT SUM", "schema index")
    print("explain-schema index ok")

    _, detail_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 4,
        "method": "tools/call",
        "params": {"name": "explain-schema", "arguments": {"table": "app_users"}},
    }, session, 30)
    detail = tool_payload(result_of(detail_messages, "explain-schema app_users"))
    expect(detail, "username", "app_users")
    reject(detail, "password_hash", "app_users")
    print("explain-schema app_users ok")

    _, missing_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 5,
        "method": "tools/call",
        "params": {"name": "explain-schema", "arguments": {"table": "no_such_table"}},
    }, session, 30)
    missing = result_of(missing_messages, "explain-schema missing")
    missing_text = json.dumps(missing)
    if not missing.get("isError") and "UNKNOWN_TABLE" not in missing_text and "Unknown table" not in missing_text:
        raise Failure(f"unknown table was not rejected: {missing_text[:500]}")
    reject(missing_text, "password_hash", "unknown table")
    print("explain-schema unknown table rejected")

    _, schema_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 6,
        "method": "tools/call",
        "params": {"name": "get-schema", "arguments": {}},
    }, session, 30)
    schema = tool_payload(result_of(schema_messages, "get-schema"))
    expect(schema, "schemaVersion", "get-schema")
    expect(schema, "invoices", "get-schema")
    reject(schema, "password_hash", "get-schema")
    print("get-schema ok")

    _, search_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 7,
        "method": "tools/call",
        "params": {"name": "search-schema", "arguments": {"query": "freight revenue by city", "topK": 5}},
    }, session, 30)
    search = tool_payload(result_of(search_messages, "search-schema"))
    expect(search, "matches", "search-schema")
    expect(search, "invoices", "search-schema")
    reject(search, "password_hash", "search-schema")
    print("search-schema ok")

    _, ask_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 8,
        "method": "tools/call",
        "params": {
            "name": "ask",
            "arguments": {"question": "What is total freight revenue in Cairo?"},
        },
    }, session, args.ask_timeout)
    answer = tool_payload(result_of(ask_messages, "ask"))
    expect(answer, "SELECT", "ask")
    expect(answer, "invoices", "ask")
    expect(answer, "truncated", "ask")
    # Null fields are omitted from the structured result so it satisfies the
    # generated output schema; lean ask has no answer or "answer": null.
    compact = answer.replace(" ", "")
    if '"answer"' in compact and '"answer":null' not in compact:
        raise Failure(f"lean ask should skip the answer: {answer[:500]}")
    print("ask (lean) ok")

    _, explained_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 9,
        "method": "tools/call",
        "params": {
            "name": "ask",
            "arguments": {"question": "What is total freight revenue in Cairo?", "synthesizeAnswer": True},
        },
    }, session, args.ask_timeout)
    explained = tool_payload(result_of(explained_messages, "ask with answer"))
    explained_compact = explained.replace(" ", "")
    if '"answer"' not in explained_compact or '"answer":null' in explained_compact:
        raise Failure(f"ask with synthesizeAnswer=true returned no answer: {explained[:500]}")
    print("ask with explanation ok")

    _, dry_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 10,
        "method": "tools/call",
        "params": {
            "name": "run-sql",
            "arguments": {"sql": "SELECT COUNT(*) AS n FROM invoices", "dryRun": True},
        },
    }, session, 30)
    dry = tool_payload(result_of(dry_messages, "run-sql dryRun"))
    expect(dry, '"dryRun":true', "run-sql dryRun")
    print("run-sql dryRun ok")

    # The explicit LIMIT is the documented override for the EXPLAIN-estimate
    # fast-reject: a bare COUNT(*) plan estimates the table scan, not the one row
    # the aggregate returns.
    _, run_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 11,
        "method": "tools/call",
        "params": {
            "name": "run-sql",
            "arguments": {"sql": "SELECT COUNT(*) AS n FROM invoices LIMIT 1"},
        },
    }, session, 30)
    run = tool_payload(result_of(run_messages, "run-sql"))
    expect(run, "rowCount", "run-sql")
    expect(run, '"n"', "run-sql")
    print("run-sql ok")

    _, over_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 14,
        "method": "tools/call",
        "params": {"name": "run-sql", "arguments": {"sql": "SELECT * FROM invoices"}},
    }, session, 30)
    over_error = tool_error(result_of(over_messages, "run-sql over-cap"))
    expect(over_error, "TOO_MANY_ROWS", "run-sql over-cap")
    expect(over_error, "estimatedRows", "run-sql over-cap")
    print("run-sql over-cap rejection ok")

    _, limit_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 12,
        "method": "tools/call",
        "params": {
            "name": "run-sql",
            "arguments": {"sql": "SELECT * FROM invoices LIMIT 1000000"},
        },
    }, session, 30)
    limit_error = tool_error(result_of(limit_messages, "run-sql limit rejection"))
    expect(limit_error, "LIMIT_EXCEEDS_CAP", "run-sql limit rejection")
    expect(limit_error, '"retryable":false', "run-sql limit rejection")
    print("run-sql limit rejection ok")

    _, forbidden_messages = post(endpoint, {
        "jsonrpc": "2.0",
        "id": 13,
        "method": "tools/call",
        "params": {"name": "run-sql", "arguments": {"sql": "DELETE FROM invoices"}},
    }, session, 30)
    forbidden = tool_error(result_of(forbidden_messages, "run-sql forbidden"))
    expect(forbidden, "GUARD_REJECTED", "run-sql forbidden")
    print("run-sql non-SELECT rejection ok")

    print("PASS")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Failure as error:
        print(f"FAIL {error}", file=sys.stderr)
        raise SystemExit(1)

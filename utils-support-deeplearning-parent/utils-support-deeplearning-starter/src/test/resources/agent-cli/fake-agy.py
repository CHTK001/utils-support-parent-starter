#!/usr/bin/env python3
"""Fake Antigravity CLI (`agy`) for adapter tests.

Speaks the documented headless streaming protocol on both directions:
stdin one JSON `user` event, stdout NDJSON `init` / `step_update` / `result`.

Markers inside the prompt select behaviour:
  MODE=fail  -> terminal ERROR result (exit 1)
  MODE=tool  -> emits one tool step before the answer

The current workspace `.agents/mcp_config.json` is echoed back inside the
answer text so the test can assert what the adapter injected before the turn.
"""
import json
import os
import sys

SESSION = "0b6f3c4e-1111-4222-8333-944455556666"


def emit(obj):
    sys.stdout.write(json.dumps(obj, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def read_prompt():
    content = ""
    for raw in sys.stdin:
        line = raw.strip()
        if not line:
            continue
        try:
            event = json.loads(line)
        except json.JSONDecodeError:
            emit({"event": "result", "result": {
                "conversation_id": "", "status": "ERROR",
                "response": "", "error": "invalid JSON line",
                "usage": {"input_tokens": 0, "output_tokens": 0}}})
            raise SystemExit(1)
        if event.get("event") != "user":
            emit({"event": "result", "result": {
                "conversation_id": "", "status": "ERROR",
                "response": "", "error": "unsupported event " + str(event.get("event")),
                "usage": {"input_tokens": 0, "output_tokens": 0}}})
            raise SystemExit(1)
        message = event.get("message") or {}
        value = message.get("content")
        if isinstance(value, str):
            content = value
        elif isinstance(value, list):
            content = "".join(
                block.get("text", "") for block in value if isinstance(block, dict))
        else:
            content = ""
    return content


def workspace_mcp():
    path = os.path.join(os.getcwd(), ".agents", "mcp_config.json")
    if not os.path.isfile(path):
        return ""
    with open(path, "r", encoding="utf-8") as handle:
        return handle.read()


def main():
    prompt = read_prompt()
    mcp = workspace_mcp()
    emit({"event": "init", "conversation_id": SESSION, "init": {
        "cwd": os.getcwd(), "tools": ["run_command", "write_to_file"],
        "permission_mode": "request-review"}})
    emit({"event": "step_update", "step_update": {
        "conversation_id": SESSION, "step_index": 0, "state": "DONE",
        "step_type": "user_input"}})
    if "MODE=fail" in prompt:
        emit({"event": "result", "result": {
            "conversation_id": SESSION, "status": "ERROR", "response": "",
            "error": "model is not signed in", "num_turns": 0,
            "usage": {"input_tokens": 0, "output_tokens": 0}}})
        raise SystemExit(1)
    if "MODE=tool" in prompt:
        emit({"event": "step_update", "step_update": {
            "conversation_id": SESSION, "step_index": 1, "state": "ACTIVE",
            "step_type": "tool", "tool_name": "run_command",
            "tool_info": {"name": "run_command",
                          "parameters": {"CommandLine": "echo hi"}}}})
        emit({"event": "step_update", "step_update": {
            "conversation_id": SESSION, "step_index": 1, "state": "DONE",
            "step_type": "tool", "tool_name": "run_command",
            "tool_info": {"name": "run_command",
                          "parameters": {"CommandLine": "echo hi"},
                          "output": "hi\n"}}})
    text = "ECHO<<" + prompt + ">>MCP<<" + mcp + ">>"
    emit({"event": "step_update", "step_update": {
        "conversation_id": SESSION, "step_index": 2, "state": "ACTIVE",
        "step_type": "agent_response", "text_delta": text[:8]}})
    emit({"event": "step_update", "step_update": {
        "conversation_id": SESSION, "step_index": 2, "state": "DONE",
        "step_type": "agent_response", "text_delta": text[8:],
        "duration_seconds": 1.5,
        "usage": {"input_tokens": 100, "output_tokens": 50,
                  "thinking_tokens": 7, "cache_read_tokens": 3,
                  "total_tokens": 150}}})
    emit({"event": "result", "result": {
        "conversation_id": SESSION, "status": "SUCCESS", "response": text,
        "num_turns": 1,
        "usage": {"input_tokens": 100, "output_tokens": 50,
                  "thinking_tokens": 7, "cache_read_tokens": 3,
                  "total_tokens": 150}}})


if __name__ == "__main__":
    main()

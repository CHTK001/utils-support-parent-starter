#!/usr/bin/env python3
"""假 CLI（Claude Code stream-json 形状），供端到端验证适配器真实执行路径。

模式由 stdin 提示词里的标记决定：
  MODE=budget -> 吐大量 usage，触发预算熔断
  MODE=tokens -> 吐固定 usage 并成功完成
  其它        -> 回显收到的完整提示词（用于断言记忆注入/系统提示）
"""
import json
import sys


def emit(obj):
    sys.stdout.write(json.dumps(obj, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def main():
    prompt = sys.stdin.read() or ""
    mode = "echo"
    if "MODE=budget" in prompt:
        mode = "budget"
    elif "MODE=tokens" in prompt:
        mode = "tokens"

    emit({"type": "system", "session_id": "11111111-2222-3333-4444-555555555555"})

    if mode == "budget":
        # 每次 500 token，吐 20 次 = 10000 token；maxTotalTokens=1000 必然熔断。
        for _ in range(20):
            emit({"type": "assistant",
                  "message": {"content": [{"type": "text", "text": "x"}]}})
            emit({"type": "result", "subtype": "success", "is_error": False,
                  "usage": {"input_tokens": 250, "output_tokens": 250}})
        return

    if mode == "tokens":
        emit({"type": "assistant",
              "message": {"content": [{"type": "text", "text": "TOKENS-OK"}]}})
        emit({"type": "result", "subtype": "success", "is_error": False,
              "usage": {"input_tokens": 100, "output_tokens": 50}})
        return

    # echo：把收到的完整提示词回吐，用定界符包住便于断言。
    emit({"type": "assistant",
          "message": {"content": [{"type": "text",
                                   "text": "PROMPT<<" + prompt + ">>PROMPT"}]}})
    emit({"type": "result", "subtype": "success", "is_error": False,
          "usage": {"input_tokens": 1, "output_tokens": 1}})


if __name__ == "__main__":
    main()

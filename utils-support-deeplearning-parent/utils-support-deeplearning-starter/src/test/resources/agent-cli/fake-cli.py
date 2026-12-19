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
    elif "MODE=tool-blocks" in prompt:
        mode = "tool-blocks"

    emit({"type": "system", "session_id": "11111111-2222-3333-4444-555555555555"})

    # 编排模式：主 Agent 回合产出可解析的委派标记 / 计划，供 CLI 本地编排断言。
    if "【委派协议】" in prompt:
        # ROUTER / AUTO 主回合：输出委派标记，交给子 Agent。
        if "AUTO-NO-DELEGATE" in prompt:
            # AUTO 自主决定不委派：直接作答，不出标记。
            emit({"type": "assistant",
                  "message": {"content": [{"type": "text",
                                           "text": "主Agent自主完成，无需委派"}]}})
        else:
            emit({"type": "assistant",
                  "message": {"content": [{"type": "text",
                                           "text": "委派判定：交给研究员处理 [[DELEGATE:researcher]]"}]}})
        emit({"type": "result", "subtype": "success", "is_error": False,
              "usage": {"input_tokens": 100, "output_tokens": 50}})
        return
    if "【规划阶段】" in prompt:
        # PLAN_AND_EXECUTE 第一回合：只出计划，不执行。
        emit({"type": "assistant",
              "message": {"content": [{"type": "text",
                                       "text": "1. 拆解需求\n2. 检索资料\n3. 汇总成稿"}]}})
        emit({"type": "result", "subtype": "success", "is_error": False,
              "usage": {"input_tokens": 100, "output_tokens": 50}})
        return
    if "【执行阶段】" in prompt:
        # PLAN_AND_EXECUTE 第二回合：按注入的计划执行。
        emit({"type": "assistant",
              "message": {"content": [{"type": "text",
                                       "text": "EXEC-ANSWER 按计划完成"}]}})
        emit({"type": "result", "subtype": "success", "is_error": False,
              "usage": {"input_tokens": 100, "output_tokens": 50}})
        return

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

    if mode == "tool-blocks":
        # 模拟 Claude 的 stream-json：工具调用在 assistant.message.content 的
        # tool_use 块里，事件类型是 assistant（预算计数必须按块统计）。
        emit({"type": "assistant",
              "message": {"content": [
                  {"type": "tool_use", "id": "toolu_1", "name": "bash",
                   "input": {"command": "echo 1"}},
                  {"type": "tool_use", "id": "toolu_2", "name": "bash",
                   "input": {"command": "echo 2"}}]}})
        emit({"type": "assistant",
              "message": {"content": [{"type": "text", "text": "TOOL_BLOCKS_DONE"}]}})
        emit({"type": "result", "subtype": "success", "is_error": False,
              "usage": {"input_tokens": 10, "output_tokens": 5}})
        return

    # echo：把收到的完整提示词回吐，用定界符包住便于断言。
    emit({"type": "assistant",
          "message": {"content": [{"type": "text",
                                   "text": "PROMPT<<" + prompt + ">>PROMPT"}]}})
    emit({"type": "result", "subtype": "success", "is_error": False,
          "usage": {"input_tokens": 1, "output_tokens": 1}})


if __name__ == "__main__":
    main()

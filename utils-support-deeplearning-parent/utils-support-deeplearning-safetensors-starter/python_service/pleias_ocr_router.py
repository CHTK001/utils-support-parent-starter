#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Pleias-OCR 轻量 CPU 前置分流 + PaddleOCR-VL 重型节点路由。

来源：https://mp.weixin.qq.com/s/QS-wmI06RmREgyTbqLFSog
Pleias-OCR：https://huggingface.co/PleIAs/Pleias-OCR-Extended （MIT，纯 CPU FP32 ONNX）

设计：
  - 日常规整页面 → Pleias-OCR（CPU，多模块按需加载，核心约 40MB）
  - 识别出的 Markdown 经 needs_heavy_fallback 规则校验（残缺表格 / 异常占位符 / 过短页 /
    金额字段截断）→ 命中少数复杂页才转交重型节点
  - 重型节点在本机 Python sidecar 内调用 PaddleOCR-VL 1.8（paddleocr 3.8+ / paddlepaddle 3.3+），
    同一 /infer 端点按 model_name 选择，CPU 可跑（paddlex 自动选用可用设备）。

离线自检：python pleias_ocr_router.py --self-test
"""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path
from typing import Any

# hf-mirror 优先（国内可达）；可以用 HF_ENDPOINT 覆盖
HF_ENDPOINT = "http://localhost"  # 占位，实际用 huggingface_hub 的 HF_ENDPOINT 环境变量

PLEIAS_REPO = "PleIAs/Pleias-OCR-Extended"
PLEIAS_CORE_REPO = "PleIAs/Pleias-OCR"


def needs_heavy_fallback(md_text: str) -> tuple[bool, str]:
    """轻量校验规则：检测列数不齐的残缺表格、过短页或乱码占位符，命中时转交重型模型。

    Args:
        md_text: Pleias-OCR 输出的 Markdown 正文

    Returns:
        (是否转重型, 原因)
    """
    clean = (md_text or "").strip()
    if len(clean) < 15:
        return True, "提取正文少于15字(疑似印章遮挡或空白模糊页)"

    bad_chars = sum(1 for ch in clean if ch in ("\ufffd", "□", "■"))
    if bad_chars / max(len(clean), 1) > 0.02:
        return True, f"异常占位符比例偏高({bad_chars}处)"

    table_rows = [ln.strip() for ln in clean.splitlines()
                  if ln.strip().startswith("|") and ln.strip().endswith("|")]
    if len(table_rows) >= 2:
        col_counts = {ln.count("|") for ln in table_rows}
        if len(col_counts) > 1:
            return True, "表格跨行竖线列数不一致(建议转交 PaddleOCR-VL 重扫)"

    if re.search(r"(合计|金额|税额)\s*[\n|]*\s*$", clean):
        return True, "金额关键字段末尾疑似跨栏截断"

    return False, "版面规整，CPU 轻量识别直接通过"


class PleiasOcrRunner:
    """Pleias-OCR CPU 轻量识别 runner（模型按需下载，懒加载）。"""

    def __init__(self, model_root: Path, repo: str = PLEIAS_REPO, threads: int = 4):
        self.model_root = Path(model_root)
        self.repo = repo
        self.threads = int(threads)
        self._ocr = None

    def _load(self):
        if self._ocr is not None:
            return
        import os
        import sys
        # Windows 下 Python 默认 GBK：Pleias 的 Path.read_text() 未指定编码，
        # 读 vocabs.json（含 UTF-8 多字节）会抛 UnicodeDecodeError。统一兜底 UTF-8。
        if sys.platform == "win32":
            import pathlib
            _orig = pathlib.Path.read_text
            pathlib.Path.read_text = lambda self, encoding="utf-8", errors=None: _orig(
                self, encoding=encoding, errors=errors)
        from huggingface_hub import snapshot_download

        # hf-mirror 国内可达；环境变量 HF_ENDPOINT 由调用方/部署侧设置
        endpoint = os.environ.get("HF_ENDPOINT", "https://hf-mirror.com")
        os.environ["HF_ENDPOINT"] = endpoint
        local = self.model_root / "_hf_local" / self.repo.replace("/", "_")
        local.mkdir(parents=True, exist_ok=True)
        model_dir = snapshot_download(
            repo_id=self.repo,
            local_dir=str(local),
            allow_patterns=[
                "pleias_ocr/*", "pleias_ocr/**/*", "onnx/*", "manifest.json",
                # 手写语言模型较大，按需下载：默认禁掉 c6bin/pkl，manifest 会自动跳过缺失模块
            ],
            ignore_patterns=["onnx/engram_v2_31lang/*"],
        )
        if model_dir not in sys.path:
            sys.path.insert(0, model_dir)
        from pleias_ocr import PleiasOCR
        self._ocr = PleiasOCR(f"{model_dir}/onnx", threads=self.threads)

    def predict(self, image_path: str | Path, include_furniture: bool = False) -> dict:
        self._load()
        res = self._ocr.predict_file(str(image_path), include_furniture=include_furniture)
        md = res.get("markdown", "") or ""
        fallback, reason = needs_heavy_fallback(md)
        return {
            "markdown": md,
            "json": res.get("json"),
            "latency_s": res.get("latency_s"),
            "route_to_heavy": fallback,
            "reason": reason,
        }


class PaddleVlRunner:
    """重型节点：PaddleOCR-VL 1.8（paddleocr 3.8+ / paddlepaddle 3.3+）。

    本机 sidecar 内直接调用；PaddleOCR 3.8 用独立的 PaddleOCRVL 类承载 VL 管线，
    native 后端自动下载 ~/.paddlex/official_models/PaddleOCR-VL-1.8，CPU 可跑，
    有 GPU 时 paddlex 自动选用。
    """

    def __init__(self, model_root: Path, use_gpu: bool | None = None):
        self.model_root = Path(model_root)
        self._use_gpu = use_gpu
        self._ocr = None

    def _load(self):
        if self._ocr is not None:
            return
        import paddleocr
        use_gpu = self._use_gpu
        if use_gpu is None:
            try:
                import paddle
                use_gpu = paddle.device.cuda.device_count() > 0
            except Exception:
                use_gpu = False
        # PaddleOCR 3.8 已移除 PaddleOCR(use_gpu=...)，VL 管线是独立类 PaddleOCRVL
        # vl_rec_backend='native' 走本机推理；其余 vllm-server/sglang-server 等需外部服务
        self._ocr = paddleocr.PaddleOCRVL(vl_rec_backend="native")
        self._loaded_use_gpu = use_gpu

    @staticmethod
    def _extract_text(res: Any) -> str:
        """从 PaddleOCRVL 结果中提取 Markdown 正文。

        3.8 的 result.json 结构为 {'res': {'parsing_res_list': [{'block_content': ...}, ...]}}；
        同时兼容旧版/其它管线的 rec_texts 与纯 dict 形态。
        """
        if res is None:
            return ""
        data = res.json if hasattr(res, "json") else res
        if isinstance(data, dict) and "res" in data:
            data = data["res"]
        if isinstance(data, dict):
            blocks = data.get("parsing_res_list")
            if isinstance(blocks, list):
                parts = []
                for b in blocks:
                    if isinstance(b, dict):
                        text = b.get("block_content") or b.get("text") or ""
                        if isinstance(text, list):
                            text = "".join(str(x) for x in text)
                        parts.append(str(text))
                    elif b is not None:
                        parts.append(str(b))
                return "\n".join(p for p in parts if p)
            texts = data.get("rec_texts") or data.get("text")
            if isinstance(texts, list):
                return "\n".join(str(x) for x in texts if x)
            if isinstance(texts, str):
                return texts
        return ""

    def predict(self, image_path: str | Path) -> dict:
        self._load()
        results = self._ocr.predict(str(image_path))
        texts = [self._extract_text(r) for r in (results or [])]
        return {
            "markdown": "\n".join(t for t in texts if t),
            "engine": "paddleocr-vl",
            "use_gpu": getattr(self, "_loaded_use_gpu", False),
        }


def route_document(image_path: str | Path, model_root: Path,
                   repo: str = PLEIAS_REPO, threads: int = 4,
                   force_heavy: bool = False) -> dict:
    """双层路由：Pleias-OCR 轻量识别 → 规则判定 → 命中则转 PaddleOCR-VL 重型节点。

    Args:
        image_path: 待识别图片路径
        model_root: 模型根目录（Pleias 权重放其 _hf_local 子目录）
        repo: Pleias 仓库名（base / extended）
        threads: ONNX Runtime 线程数
        force_heavy: 跳过轻量识别直接走重型（用于验证重型节点）

    Returns:
        dict: markdown / engine / route_to_heavy / reason / light / heavy
    """
    light_runner = PleiasOcrRunner(model_root, repo=repo, threads=threads)
    if force_heavy:
        heavy = PaddleVlRunner(model_root).predict(image_path)
        return {
            "markdown": heavy["markdown"], "engine": heavy["engine"],
            "route_to_heavy": True, "reason": "force_heavy", "light": None, "heavy": heavy,
        }
    light = light_runner.predict(image_path)
    if not light["route_to_heavy"]:
        return {
            "markdown": light["markdown"], "engine": "pleias-ocr",
            "route_to_heavy": False, "reason": light["reason"], "light": light, "heavy": None,
        }
    heavy = PaddleVlRunner(model_root).predict(image_path)
    return {
        "markdown": heavy["markdown"], "engine": heavy["engine"],
        "route_to_heavy": True, "reason": light["reason"], "light": light, "heavy": heavy,
    }


def make_safetensor_runner(model_name: str, model_type: str, model_root: Path, entry: dict):
    """适配 safetensor_service.py 的 runner 契约（构造 + run(inputs, params)）。"""
    class _Adapter:
        def __init__(self):
            self.model_name = model_name
            self.model_type = model_type
            self.model_root = Path(model_root)
            self.entry = entry
            self._impl = None
            self._loaded = False

        def _ensure(self):
            if self._impl is not None:
                return
            kind = self.entry.get("runner")
            if kind == "pleias_ocr":
                # 内置双层路由：轻量识别 → 规则判定 → 命中转 PaddleOCR-VL
                repo = self.entry.get("repo", PLEIAS_REPO)
                self._impl = ("route", PleiasOcrRunner(self.model_root, repo=repo,
                                                       threads=int(self.entry.get("threads", 4))))
            else:
                self._impl = ("heavy", PaddleVlRunner(self.model_root))
            self._loaded = True

        def run(self, inputs: dict, params: dict | None = None) -> dict:
            self._ensure()
            params = params or {}
            kind, impl = self._impl
            image = inputs.get("image") or inputs.get("path") or inputs.get("image_path")
            if image is None and inputs.get("image_base64"):
                import base64
                import tempfile
                raw = base64.b64decode(inputs["image_base64"])
                with tempfile.NamedTemporaryFile(suffix=".png", delete=False) as f:
                    f.write(raw)
                    image = f.name
            if not image:
                raise ValueError("缺少 image/path/image_base64 输入")
            if kind == "route":
                return route_document(image, self.model_root,
                                      repo=self.entry.get("repo", PLEIAS_REPO),
                                      threads=int(self.entry.get("threads", 4)),
                                      force_heavy=bool(params.get("force_heavy")))
            return impl.predict(image)

    return _Adapter()


def run_self_test() -> int:
    """离线自检分流规则（不依赖模型权重）。"""
    samples = [
        ("常规采购合同页",
         "## 第三条 交付与验收\n乙方应于签约后十五个工作日内交付离线授权介质，甲方核验无误后出具书面签收单。",
         False),
        ("错位合并财务表",
         "| 科目 | 一季度 | 二季度 | 备注 |\n| --- | --- | --- | --- |\n"
         "| 研发算力支出 | 128,400.00 | 96,200.00 |\n| 印章遮挡行 | 45,000.00 | □□□ | 核销 |",
         True),
        ("空白模糊页", "   ", True),
        ("金额截断页", "本页合计金额\n", True),
    ]
    print("=== Pleias-OCR 分流规则离线自检 ===")
    failed = 0
    for name, md, expect in samples:
        fb, why = needs_heavy_fallback(md)
        ok = fb == expect
        failed += 0 if ok else 1
        print(f"  {'PASS' if ok else 'FAIL'} {name} -> "
              f"{'转交飞桨节点精扫' if fb else 'CPU直出通过'} ({why})")
    print(f"==== RESULT pass={len(samples) - failed} fail={failed}")
    return 1 if failed else 0


if __name__ == "__main__":
    if "--self-test" in sys.argv or len(sys.argv) == 1:
        sys.exit(run_self_test())
    # 命令行：python pleias_ocr_router.py <image> [--model-root DIR] [--force-heavy]
    args = sys.argv[1:]
    image = args[0]
    root = Path("D:/safetensor_models")
    force = "--force-heavy" in args
    if "--model-root" in args:
        root = Path(args[args.index("--model-root") + 1])
    result = route_document(image, root, force_heavy=force)
    print(json.dumps(result, ensure_ascii=False, indent=2)[:2000])

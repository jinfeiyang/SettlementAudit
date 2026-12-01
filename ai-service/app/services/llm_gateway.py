"""LLM 网关（C1 简化形态）：模型切换、上下文组装、结构化输出、超时重试、Tokens 审计。

硬约束（权限边界）：输出仅为建议/解释/报告文字；不写库、不改金额、不置结论。
"""
from __future__ import annotations

import asyncio
import json
import logging
import random
from typing import Any

import httpx

from app.core.config import get_settings

logger = logging.getLogger(__name__)

# 复用 HTTP 连接，避免每次调用都重新握手（大模型服务多为 https，握手开销明显）
_client: httpx.AsyncClient | None = None

# 全局并发闸门：核查会并发请求多条疑点，网关按 QPS 限流，超过配额即 429
_semaphore: asyncio.Semaphore | None = None


def _get_semaphore() -> asyncio.Semaphore:
    global _semaphore
    if _semaphore is None:
        _semaphore = asyncio.Semaphore(max(1, get_settings().llm_max_concurrency))
    return _semaphore


def _retry_delay(headers, attempt: int, base: float) -> float:
    """优先采用网关给的 Retry-After，否则指数退避 + 抖动（最多等 30s）。"""
    raw = (headers or {}).get("retry-after")
    if raw:
        try:
            return max(0.0, min(float(raw), 30.0))
        except (TypeError, ValueError):
            pass
    return min(base * (2 ** attempt) + random.uniform(0, 0.5), 30.0)

# 按任务收紧输出上限：日志段只需短文本，过大 max_tokens 会显著拉长生成时间
_TASK_MAX_TOKENS = {"ATTRIBUTION": 220, "REPORT": 420, "ALIGN": 800}


def _get_client(timeout: float) -> httpx.AsyncClient:
    global _client
    if _client is None or _client.is_closed:
        _client = httpx.AsyncClient(timeout=timeout)
    return _client


def _plain_text(content: str) -> str:
    """把模型常见的 ```json {...} ``` 包裹解析为纯文本，取 advice/suggestion/attribution 字段。

    模型即便被要求输出纯文本也常返回 JSON 代码块，直接存进报告会出现代码围栏。
    解析失败时退化为去掉代码围栏的原文本，绝不丢内容。
    """
    text = (content or "").strip()
    if text.startswith("```"):
        text = text.split("\n", 1)[-1] if "\n" in text else text
        if text.endswith("```"):
            text = text[:-3]
        text = text.strip()
    try:
        data = json.loads(text)
    except (json.JSONDecodeError, TypeError):
        return text
    if isinstance(data, dict):
        parts = []
        for key in ("advice", "suggestion", "attribution", "content", "text"):
            value = data.get(key)
            if isinstance(value, str) and value.strip():
                parts.append(value.strip())
        if parts:
            return "\n".join(parts)
    return text

TASK_INSTRUCTIONS = {
    "ATTRIBUTION": (
        "任务：为造价预审疑点生成归因解释与核查建议。"
        "要求：不超过 120 字，说明应核对哪些资料、依据什么口径，禁止给出金额判定或审计结论。"
    ),
    "REPORT": (
        "任务：撰写预审报告中的文字段落（概况/建议）。"
        "要求：不超过 300 字，客观、可执行；不得编造数据，不得修改或推演金额，不得下最终结论。"
    ),
    "ALIGN": (
        "任务：图纸分项与清单分项的语义对齐。"
        "要求：仅输出 JSON，格式 {\"matches\":[{\"drawing\":\"...\",\"boq\":\"...\",\"confidence\":0.0}]}，"
        "confidence 取值 0~1；不要输出金额。"
    ),
}


class LlmNotConfigured(RuntimeError):
    """LLM 未配置（元景/vLLM 均不可用）"""


class LlmRateLimited(RuntimeError):
    """模型网关限流（429），重试后仍失败"""


def _completion_url(base_url: str) -> str:
    base = (base_url or "").rstrip("/")
    if base.endswith("/chat/completions"):
        return base
    if base.endswith("/v1"):
        return f"{base}/chat/completions"
    return f"{base}/v1/chat/completions"


def _build_messages(task_type: str, prompt: str, context: dict[str, Any] | None) -> list[dict[str, str]]:
    settings = get_settings()
    system = settings.ai_boundary_prompt
    instruction = TASK_INSTRUCTIONS.get(task_type, TASK_INSTRUCTIONS["ATTRIBUTION"])
    messages = [{"role": "system", "content": f"{system}\n{instruction}"}]
    user_content = prompt.strip()
    if context:
        user_content += "\n\n[上下文]\n" + json.dumps(context, ensure_ascii=False, indent=2)
    messages.append({"role": "user", "content": user_content})
    return messages


async def chat(task_type: str, prompt: str, context: dict[str, Any] | None = None) -> dict[str, Any]:
    settings = get_settings()
    if not (settings.llm_base_url and settings.llm_api_key):
        raise LlmNotConfigured("LLM 未配置（AI_LLM_BASE_URL / AI_LLM_API_KEY）")

    payload = {
        "model": settings.llm_model,
        "messages": _build_messages(task_type, prompt, context),
        "temperature": settings.llm_temperature,
        "max_tokens": min(settings.llm_max_tokens, _TASK_MAX_TOKENS.get(task_type, settings.llm_max_tokens)),
    }
    if task_type == "ALIGN":
        payload["response_format"] = {"type": "json_object"}

    url = _completion_url(settings.llm_base_url)
    headers = {"Authorization": f"Bearer {settings.llm_api_key}", "Content-Type": "application/json"}

    last_error: Exception | None = None
    for attempt in range(settings.llm_max_retries + 1):
        try:
            # 每次请求前抢闸门，等待重试期间不占并发坑位
            async with _get_semaphore():
                client = _get_client(settings.llm_timeout_seconds)
                response = await client.post(url, headers=headers, json=payload)
            if response.status_code == 429:
                wait = _retry_delay(response.headers, attempt, settings.llm_retry_backoff_seconds)
                logger.warning("LLM 网关限流 429（第 %s 次），%.1fs 后重试", attempt + 1, wait)
                last_error = LlmRateLimited("大模型网关限流（429 Too Many Requests）")
                if attempt < settings.llm_max_retries:
                    await asyncio.sleep(wait)
                    continue
                raise last_error
            response.raise_for_status()
            body = response.json()
            choice = (body.get("choices") or [{}])[0]
            content = (choice.get("message") or {}).get("content") or ""
            usage = body.get("usage") or {}
            tokens = int(usage.get("total_tokens") or 0)
            logger.info("LLM 调用成功 task=%s model=%s tokens=%s", task_type, body.get("model"), tokens)
            # 文本类任务去掉模型常带的 json 代码围栏；结构化任务保留 JSON 供调用方解析并校验引用
            result_content = content.strip() if task_type in {"ALIGN", "ATTRIBUTION"} else _plain_text(content)
            return {
                "content": result_content,
                "model": body.get("model") or settings.llm_model,
                "tokens_used": tokens,
            }
        except LlmRateLimited:
            raise
        except Exception as exc:  # noqa: BLE001 网关需容忍模型侧抖动
            last_error = exc
            logger.warning("LLM 调用失败（第 %s 次）: %s", attempt + 1, exc)
            if attempt < settings.llm_max_retries:
                await asyncio.sleep(settings.llm_retry_backoff_seconds * (attempt + 1))
    # 不加重复前缀：上层（routes_llm）与 Java 侧各自只补一次上下文
    raise RuntimeError(str(last_error) if last_error else "LLM 调用失败")


def check_json(content: str) -> Any:
    """护栏：结构化任务输出 JSON 校验（失败返回 None，由调用方降级）。"""
    try:
        return json.loads(content)
    except (json.JSONDecodeError, TypeError):
        return None

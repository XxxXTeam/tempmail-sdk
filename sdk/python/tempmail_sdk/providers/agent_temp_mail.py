"""
Agent Temp Mail 渠道 — https://agent-temp-mail.com

创建: POST /v1/bootstrap → address + Ed25519 私钥（PKCS8 base64url）。
收件: 私钥作为 Bearer 令牌调用 POST /v1/easy 工具接口：
      list_messages 列摘要，get_message 取正文（仅纯文本）。
"""

from typing import List

from .. import http as tm_http
from ..normalize import normalize_email
from ..types import Email, EmailInfo

CHANNEL = "agent-temp-mail"
BASE_URL = "https://agent-temp-mail.com"
_HEADERS = {"Accept": "application/json", "Content-Type": "application/json"}


def generate_email(**kwargs) -> EmailInfo:
    """创建密钥派生地址，私钥即读取凭据"""
    resp = tm_http.post(f"{BASE_URL}/v1/bootstrap", headers=_HEADERS, json={}, timeout=20)
    resp.raise_for_status()
    data = resp.json()
    address = str(data.get("address") or "").strip()
    key = str(data.get("private_key_pkcs8") or "").strip()
    if not address or not key:
        raise ValueError("agent-temp-mail: 无效的创建响应")
    return EmailInfo(channel=CHANNEL, email=address, _token=key)


def _easy(token: str, tool: str, arguments: dict) -> dict:
    """调用 /v1/easy 工具接口并返回 result 数据"""
    resp = tm_http.post(
        f"{BASE_URL}/v1/easy",
        headers={**_HEADERS, "Authorization": f"Bearer {token}"},
        json={"tool": tool, "arguments": arguments},
        timeout=20,
    )
    resp.raise_for_status()
    result = resp.json().get("result")
    if not isinstance(result, dict):
        raise ValueError("agent-temp-mail: 无效的响应")
    return result


def get_emails(email: str, token: str) -> List[Email]:
    """列出消息并逐封读取正文"""
    page = _easy(token, "list_messages", {})
    messages = page.get("messages") or []

    out: List[Email] = []
    for item in messages:
        message_id = str(item.get("id") or "").strip()
        if not message_id:
            continue
        try:
            raw = _easy(token, "get_message", {"message_id": message_id})
        except Exception:
            continue
        out.append(
            normalize_email(
                {
                    "id": raw.get("id") or message_id,
                    "from": raw.get("sender"),
                    "subject": raw.get("subject"),
                    "text": raw.get("text"),
                    "received_at": raw.get("received_at"),
                },
                email,
            )
        )
    return out

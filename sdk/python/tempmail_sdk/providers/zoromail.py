"""
ZoroMail 渠道 — https://zoromail.com

会话式 JSON API：POST /api.php 携带 op 操作码。
创建 op=generate → email + Bearer token；收件 op=inbox 列摘要，
op=message 取正文。需带 Origin/Referer 通过站点来源校验。
"""

from typing import List

from .. import http as tm_http
from ..normalize import normalize_email
from ..types import Email, EmailInfo

CHANNEL = "zoromail"
API_URL = "https://zoromail.com/api.php"
_HEADERS = {
    "Accept": "application/json",
    "Content-Type": "application/json",
    "Origin": "https://zoromail.com",
    "Referer": "https://zoromail.com/",
}


def _call(payload: dict, token: str = "") -> dict:
    headers = dict(_HEADERS)
    if token:
        headers["Authorization"] = f"Bearer {token}"
    resp = tm_http.post(API_URL, headers=headers, json=payload, timeout=20)
    resp.raise_for_status()
    data = resp.json()
    if not data.get("ok"):
        raise ValueError("zoromail: 服务返回失败")
    return data


def generate_email(**kwargs) -> EmailInfo:
    """创建邮箱，返回的 token 即后续读取凭据"""
    data = _call({"op": "generate"})
    address = str(data.get("email") or "").strip()
    token = str(data.get("token") or "").strip()
    if not address or not token:
        raise ValueError("zoromail: 无效的创建响应")
    return EmailInfo(
        channel=CHANNEL,
        email=address,
        _token=token,
        expires_at=data.get("expires_at"),
    )


def get_emails(email: str, token: str) -> List[Email]:
    """读取邮件列表并逐封拉取正文"""
    inbox = _call({"op": "inbox"}, token)
    messages = inbox.get("messages") or []

    out: List[Email] = []
    for item in messages:
        try:
            message_id = int(item.get("id"))
        except (TypeError, ValueError):
            continue
        try:
            detail = _call({"op": "message", "id": message_id}, token)
        except Exception:
            continue
        out.append(
            normalize_email(
                {
                    "id": detail.get("id") or message_id,
                    "from": detail.get("from"),
                    "subject": detail.get("subject"),
                    "text": detail.get("body_text"),
                    "html": detail.get("body_html"),
                    "received_at": detail.get("received_at"),
                    "attachments": detail.get("attachments"),
                },
                email,
            )
        )
    return out

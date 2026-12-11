"""
YelMail 渠道 — https://yelmail.com

创建: POST /api/v1/inboxes（匿名）→ data.inbox{id,address,expiresAt} + data.token。
收件: GET /api/v1/inboxes/{id}/messages（X-Inbox-Token 头）列摘要，
      逐封 GET /api/v1/messages/{id} 取正文。
令牌内部保存为 "inboxID|token" 组合。
"""

from typing import List
from urllib.parse import quote

from .. import http as tm_http
from ..normalize import normalize_email
from ..types import Email, EmailInfo

CHANNEL = "yelmail"
BASE_URL = "https://yelmail.com/api/v1"
_HEADERS = {"Accept": "application/json", "Content-Type": "application/json"}


def generate_email(**kwargs) -> EmailInfo:
    """匿名创建收件箱，返回地址与读取令牌"""
    resp = tm_http.post(f"{BASE_URL}/inboxes", headers=_HEADERS, json={}, timeout=20)
    resp.raise_for_status()
    data = resp.json().get("data") or {}
    inbox = data.get("inbox") or {}
    token = str(data.get("token") or "").strip()
    address = str(inbox.get("address") or "").strip()
    inbox_id = str(inbox.get("id") or "").strip()
    if not address or not token or not inbox_id:
        raise ValueError("yelmail: 无效的创建响应")
    return EmailInfo(
        channel=CHANNEL,
        email=address,
        _token=f"{inbox_id}|{token}",
        expires_at=inbox.get("expiresAt"),
    )


def _get_message(inbox_token: str, message_id: str) -> dict:
    """读取单封邮件正文"""
    resp = tm_http.get(
        f"{BASE_URL}/messages/{quote(message_id, safe='')}",
        headers={"Accept": "application/json", "X-Inbox-Token": inbox_token},
        timeout=20,
    )
    resp.raise_for_status()
    return resp.json().get("data") or {}


def get_emails(email: str, token: str) -> List[Email]:
    """读取摘要列表并逐封拉取正文"""
    parts = (token or "").split("|", 1)
    if len(parts) != 2 or not parts[0] or not parts[1]:
        raise ValueError("yelmail: 无效的会话令牌")
    inbox_id, inbox_token = parts

    resp = tm_http.get(
        f"{BASE_URL}/inboxes/{quote(inbox_id, safe='')}/messages",
        headers={"Accept": "application/json", "X-Inbox-Token": inbox_token},
        timeout=20,
    )
    resp.raise_for_status()
    items = (resp.json().get("data") or {}).get("items") or []

    out: List[Email] = []
    for item in items:
        message_id = str(item.get("id") or "").strip()
        if not message_id:
            continue
        try:
            detail = _get_message(inbox_token, message_id)
        except Exception:
            continue
        sender = detail.get("from") or {}
        out.append(
            normalize_email(
                {
                    "id": detail.get("id") or message_id,
                    "from": sender.get("address") if isinstance(sender, dict) else sender,
                    "subject": detail.get("subject"),
                    "text": detail.get("text"),
                    "html": detail.get("html"),
                    "date": detail.get("receivedAt"),
                    "attachments": detail.get("attachments"),
                },
                email,
            )
        )
    return out

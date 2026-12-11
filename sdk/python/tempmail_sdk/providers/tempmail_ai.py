"""
TempMail.ai 渠道 — https://www.tempmail.ai

创建: POST /api/v1/accounts → address + password；POST /api/v1/token 换 Bearer。
收件: GET /api/v1/messages 列摘要，GET /api/v1/messages/{id} 取正文（text/html）。
"""

from typing import List
from urllib.parse import quote

from .. import http as tm_http
from ..normalize import normalize_email
from ..types import Email, EmailInfo

CHANNEL = "tempmail-ai"
BASE_URL = "https://www.tempmail.ai/api/v1"
_HEADERS = {"Accept": "application/json", "Content-Type": "application/json"}


def generate_email(**kwargs) -> EmailInfo:
    """创建邮箱并换取读取令牌"""
    create = tm_http.post(f"{BASE_URL}/accounts", headers=_HEADERS, json={}, timeout=20)
    create.raise_for_status()
    account = create.json()
    address = str(account.get("address") or "").strip()
    password = str(account.get("password") or "").strip()
    if not address or not password:
        raise ValueError("tempmail.ai: 无效的创建响应")

    token_resp = tm_http.post(
        f"{BASE_URL}/token",
        headers=_HEADERS,
        json={"address": address, "password": password},
        timeout=20,
    )
    token_resp.raise_for_status()
    token = str(token_resp.json().get("token") or "").strip()
    if not token:
        raise ValueError("tempmail.ai: 未获取到令牌")
    return EmailInfo(
        channel=CHANNEL,
        email=address,
        _token=token,
        expires_at=account.get("expires_at"),
    )


def _get_message(token: str, message_id: str) -> dict:
    """拉取单封邮件正文"""
    resp = tm_http.get(
        f"{BASE_URL}/messages/{quote(message_id, safe='')}",
        headers={"Accept": "application/json", "Authorization": f"Bearer {token}"},
        timeout=20,
    )
    resp.raise_for_status()
    return resp.json()


def get_emails(email: str, token: str) -> List[Email]:
    """读取邮件列表并逐封拉取正文"""
    resp = tm_http.get(
        f"{BASE_URL}/messages",
        headers={"Accept": "application/json", "Authorization": f"Bearer {token}"},
        timeout=20,
    )
    resp.raise_for_status()
    items = resp.json().get("items") or []

    out: List[Email] = []
    for item in items:
        message_id = str(item.get("id") or "").strip()
        if not message_id:
            continue
        try:
            raw = _get_message(token, message_id)
        except Exception:
            continue
        out.append(
            normalize_email(
                {
                    "id": raw.get("id") or message_id,
                    "from": raw.get("from"),
                    "subject": raw.get("subject"),
                    "text": raw.get("text"),
                    "html": raw.get("html"),
                    "created_at": raw.get("created_at"),
                    "attachments": raw.get("attachments"),
                },
                email,
            )
        )
    return out

"""
anonibox 渠道 — https://www.anonibox.com/api

纯 REST，免 key，Bearer token 认证，24h TTL。
创建：POST /api/inbox（body {}）→ 201 {address, domain, token, ...}。
列表：GET /api/inbox/{address-url-encoded}/messages（Bearer token）。
详情：GET /api/inbox/{address-url-encoded}/messages/{id}（html + text 完整正文）。

注意：必须直连 www.anonibox.com 主机 —— anonibox.com 会 307 重定向到 www，
重定向会丢弃 Authorization 头导致 401。
"""

from typing import List
from urllib.parse import quote

from .. import http as tm_http
from ..normalize import normalize_email
from ..types import Email, EmailInfo

CHANNEL = "anonibox"
BASE_URL = "https://www.anonibox.com/api"
_HEADERS = {"Accept": "application/json", "Content-Type": "application/json"}


def _auth_headers(token: str) -> dict:
    headers = dict(_HEADERS)
    headers["Authorization"] = f"Bearer {token}"
    return headers


def generate_email(**kwargs) -> EmailInfo:
    """匿名创建 anonibox 邮箱（24h TTL）"""
    resp = tm_http.post(f"{BASE_URL}/inbox", headers=_HEADERS, json={}, timeout=20)
    resp.raise_for_status()
    data = resp.json()
    address = str(data.get("address") or "").strip()
    token = str(data.get("token") or "").strip()
    if not address or not token:
        raise ValueError("anonibox: 创建响应缺少地址或 token")
    return EmailInfo(channel=CHANNEL, email=address, _token=token)


def get_emails(email: str, token: str = "") -> List[Email]:
    """获取 anonibox 邮件列表并逐封补全正文"""
    address = (email or "").strip()
    if not address:
        raise ValueError("anonibox: 邮箱地址为空")
    if not (token or "").strip():
        raise ValueError("anonibox: token 缺失")

    resp = tm_http.get(
        f"{BASE_URL}/inbox/{quote(address, safe='')}/messages",
        headers=_auth_headers(token),
        timeout=20,
    )
    resp.raise_for_status()
    listing = resp.json().get("messages") or []

    emails: List[Email] = []
    for item in listing:
        msg_id = str(item.get("id") or "")
        text_body = ""
        html_body = ""
        if msg_id:
            try:
                detail_resp = tm_http.get(
                    f"{BASE_URL}/inbox/{quote(address, safe='')}/messages/{msg_id}",
                    headers=_auth_headers(token),
                    timeout=20,
                )
                if detail_resp.status_code == 200:
                    detail = detail_resp.json()
                    text_body = str(detail.get("text") or "")
                    html_body = str(detail.get("html") or "")
            except Exception:
                pass  # 详情失败时退化为 preview
        emails.append(
            normalize_email(
                {
                    "id": msg_id,
                    "from": str(item.get("from") or ""),
                    "to": address,
                    "subject": str(item.get("subject") or ""),
                    "text": text_body or str(item.get("preview") or ""),
                    "html": html_body,
                    "date": str(item.get("receivedAt") or ""),
                }
            )
        )
    return emails

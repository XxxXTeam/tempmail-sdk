"""
MeowMail 渠道 — https://meowmail.in

创建: POST /api/v1/inboxes（body {}，默认域名 catpost.site，TTL 1 小时）→ data.address。
收件: GET /api/v1/inboxes/{address}/emails 列摘要，
      逐封 GET /api/v1/emails/{id} 取 text_body + html_body。
读取端点免密钥，地址本身即凭据。
"""

from typing import List
from urllib.parse import quote

from .. import http as tm_http
from ..normalize import normalize_email
from ..types import Email, EmailInfo

CHANNEL = "meowmail"
BASE_URL = "https://api.meowmail.in/api/v1"
_HEADERS = {"Accept": "application/json", "Content-Type": "application/json"}


def generate_email(**kwargs) -> EmailInfo:
    """匿名创建 meowmail 邮箱（默认随机域名）"""
    resp = tm_http.post(f"{BASE_URL}/inboxes", headers=_HEADERS, json={}, timeout=20)
    resp.raise_for_status()
    data = resp.json().get("data") or {}
    address = str(data.get("address") or "").strip()
    if not address:
        raise ValueError("meowmail: 创建响应缺少地址")
    return EmailInfo(channel=CHANNEL, email=address, _token="")


def get_emails(email: str, _token: str = "") -> List[Email]:
    """获取 meowmail 邮件列表并逐封补全正文"""
    address = (email or "").strip()
    if not address:
        raise ValueError("meowmail: 邮箱地址为空")

    resp = tm_http.get(
        f"{BASE_URL}/inboxes/{quote(address, safe='@')}/emails",
        headers=_HEADERS,
        timeout=20,
    )
    resp.raise_for_status()
    listing = resp.json().get("data") or []

    emails: List[Email] = []
    for item in listing:
        msg_id = str(item.get("id") or "")
        text_body = ""
        html_body = ""
        if msg_id:
            try:
                detail_resp = tm_http.get(
                    f"{BASE_URL}/emails/{msg_id}", headers=_HEADERS, timeout=20
                )
                if detail_resp.status_code == 200:
                    detail = detail_resp.json().get("data") or {}
                    text_body = str(detail.get("text_body") or "")
                    html_body = str(detail.get("html_body") or "")
            except Exception:
                # 单封详情失败不影响其余邮件
                pass
        emails.append(
            normalize_email(
                {
                    "id": msg_id,
                    "from": item.get("sender"),
                    "to": item.get("address") or address,
                    "subject": item.get("subject"),
                    "body": text_body,
                    "html": html_body,
                    "date": item.get("received_at"),
                },
                address,
            )
        )
    return emails

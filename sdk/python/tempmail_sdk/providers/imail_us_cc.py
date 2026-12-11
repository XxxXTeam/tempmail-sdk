"""
imail 渠道 — https://imail.us.cc

创建: POST /v1/inbox（可带 domain）→ address + access_token。
收件: GET /v1/inbox/{address}/messages?full=1&token=...（列表已含 text/html）。
服务支持 imail.us.cc / rerouter.online / agpm.eu.cc / indev.eu.cc 等域名。
"""

from typing import List
from urllib.parse import quote

from .. import http as tm_http
from ..normalize import normalize_email
from ..types import Email, EmailInfo

CHANNEL = "imail-us-cc"
BASE_URL = "https://imail.us.cc/v1"
_HEADERS = {"Accept": "application/json", "Content-Type": "application/json"}
SUPPORTED_DOMAINS = ("imail.us.cc", "rerouter.online", "agpm.eu.cc", "indev.eu.cc")


def is_domain_supported(domain: str) -> bool:
    """判断域名是否在服务公开域名池内"""
    return (domain or "").strip().lower() in SUPPORTED_DOMAINS


def generate_email(domain=None, **kwargs) -> EmailInfo:
    """创建邮箱，可选在服务支持的指定域名上生成"""
    payload = {}
    if domain and is_domain_supported(domain):
        payload["domain"] = domain
    resp = tm_http.post(f"{BASE_URL}/inbox", headers=_HEADERS, json=payload, timeout=20)
    resp.raise_for_status()
    data = resp.json()
    address = str(data.get("address") or "").strip()
    token = str(data.get("access_token") or "").strip()
    if not address or not token:
        raise ValueError("imail: 无效的创建响应")
    return EmailInfo(channel=CHANNEL, email=address, _token=token)


def get_emails(email: str, token: str) -> List[Email]:
    """以 full=1 读取邮件列表（含正文）"""
    endpoint = (
        f"{BASE_URL}/inbox/{quote(email, safe='')}/messages"
        f"?full=1&token={quote(token, safe='')}"
    )
    resp = tm_http.get(endpoint, headers={"Accept": "application/json"}, timeout=20)
    resp.raise_for_status()
    messages = resp.json().get("messages") or []

    out: List[Email] = []
    for item in messages:
        out.append(
            normalize_email(
                {
                    "id": item.get("id"),
                    "from": item.get("from") or item.get("from_name"),
                    "subject": item.get("subject"),
                    "text": item.get("text"),
                    "html": item.get("html"),
                    "received_at": item.get("received_at"),
                    "attachments": item.get("attachments"),
                },
                email,
            )
        )
    return out

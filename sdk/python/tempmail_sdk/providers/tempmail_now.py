"""
TempMail.now 渠道 — https://tempmail.now

站点无正式 API：GET /api/temp_email?duration=30 创建会话并下发 Cookie，
后续 GET /fetch_emails 凭 Cookie 读取整个收件箱（正文为 HTML，列表直接返回）。
本渠道使用独立临时 Session，避免 Cookie 罐污染其它渠道。
"""

from typing import List

import requests

from ..config import get_config
from ..normalize import normalize_email
from ..types import Email, EmailInfo

CHANNEL = "tempmail-now"
BASE_URL = "https://tempmail.now"


def _new_session() -> requests.Session:
    """按全局配置创建一次性会话（Cookie 由本渠道独占）"""
    config = get_config()
    sess = requests.Session()
    if config.proxy:
        sess.proxies = {"http": config.proxy, "https": config.proxy}
    sess.verify = not config.insecure
    if config.headers:
        sess.headers.update(config.headers)
    return sess


def generate_email(**kwargs) -> EmailInfo:
    """创建 30 分钟会话并保存 Cookie"""
    sess = _new_session()
    try:
        resp = sess.get(
            f"{BASE_URL}/api/temp_email?duration=30",
            headers={"Accept": "application/json"},
            timeout=20,
        )
    finally:
        sess.close()
    resp.raise_for_status()
    email = str(resp.json().get("email") or "").strip()
    cookie = "; ".join(f"{k}={v}" for k, v in resp.cookies.items())
    if not email or not cookie:
        raise ValueError("tempmail.now: 无效的创建响应")
    return EmailInfo(channel=CHANNEL, email=email, _token=cookie)


def get_emails(email: str, token: str) -> List[Email]:
    """凭 Cookie 读取收件箱"""
    sess = _new_session()
    try:
        resp = sess.get(
            f"{BASE_URL}/fetch_emails",
            headers={"Accept": "application/json", "Cookie": token},
            timeout=20,
        )
    finally:
        sess.close()
    resp.raise_for_status()
    messages = resp.json().get("emails") or []

    out: List[Email] = []
    for item in messages:
        out.append(
            normalize_email(
                {
                    "id": item.get("id"),
                    "from": item.get("from_address"),
                    "subject": item.get("subject"),
                    "body": item.get("body"),
                    "received_at": item.get("received_at"),
                    "attachments": item.get("attachments"),
                },
                email,
            )
        )
    return out

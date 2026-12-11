"""
StopMailing 渠道 — https://stopmailing.net

创建: POST /api/emails（匿名，默认 10 分钟 TTL）→ email.address。
收件: GET /api/emails/{address}/messages 列摘要（含 body），
      逐封 GET /api/emails/{address}/messages/{id} 取 body + body_html。
地址本身即读取凭据，token 可为空。

注意：服务端 JSON 字符串内存在未转义控制字符（裸换行），
必须用 strict=False 解析，否则标准解析器会报 Invalid control character。
"""

import json
from typing import List

from .. import http as tm_http
from ..normalize import normalize_email
from ..types import Email, EmailInfo

CHANNEL = "stopmailing"
BASE_URL = "https://stopmailing.net/api"
_HEADERS = {"Accept": "application/json"}


def _parse_json(resp) -> dict:
    """严格模式会拒绝裸控制字符，这里放宽以兼容服务端非法 JSON"""
    return json.loads(resp.text, strict=False)


def generate_email(**kwargs) -> EmailInfo:
    """匿名创建 stopmailing 邮箱"""
    resp = tm_http.post(f"{BASE_URL}/emails", headers=_HEADERS, timeout=20)
    resp.raise_for_status()
    data = _parse_json(resp)
    address = str(((data.get("email") or {}).get("address")) or "").strip()
    if not address:
        raise ValueError("stopmailing: 创建响应缺少地址")
    return EmailInfo(channel=CHANNEL, email=address, _token="")


def get_emails(email: str, _token: str = "") -> List[Email]:
    """获取 stopmailing 邮件列表并逐封补全正文"""
    address = (email or "").strip()
    if not address:
        raise ValueError("stopmailing: 邮箱地址为空")

    resp = tm_http.get(
        f"{BASE_URL}/emails/{address}/messages", headers=_HEADERS, timeout=20
    )
    resp.raise_for_status()
    listing = _parse_json(resp)

    emails: List[Email] = []
    for item in listing.get("messages") or []:
        body_text = str(item.get("body") or "")
        body_html = ""
        msg_id = str(item.get("id") or "")
        if msg_id:
            try:
                detail_resp = tm_http.get(
                    f"{BASE_URL}/emails/{address}/messages/{msg_id}",
                    headers=_HEADERS,
                    timeout=20,
                )
                if detail_resp.status_code == 200:
                    detail = _parse_json(detail_resp)
                    if str(detail.get("body") or "").strip():
                        body_text = str(detail.get("body"))
                    body_html = str(detail.get("body_html") or "")
            except Exception:
                # 单封详情失败不影响其余邮件
                pass
        emails.append(
            normalize_email(
                {
                    "id": msg_id,
                    "from": item.get("from"),
                    "to": item.get("to") or address,
                    "subject": item.get("subject"),
                    "body": body_text,
                    "html": body_html,
                    "date": item.get("date") or item.get("received_at"),
                },
                address,
            )
        )
    return emails

"""
Mohmal 渠道 — https://www.mohmal.com

会话型（connect.sid Cookie）：
创建: GET /en 建初始会话 → POST /en/create/random（不跟随 302）拿 connect.sid
      → GET /en/inbox 解析 data-email="xxx@yyy"。
收件: GET /en/inbox 解析 <tr data-msg-id="N"> 的 subject/time/sender 三列，
      逐封 GET /en/message/{id} 取完整 HTML 正文。
会话隔离：读取时以请求级 cookies 覆盖共享 Cookie 罐中的同名会话，避免串号。
"""

import re
from typing import List

from .. import http as tm_http
from ..normalize import normalize_email
from ..types import Email, EmailInfo

CHANNEL = "mohmal"
BASE_URL = "https://www.mohmal.com"
_HEADERS = {
    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language": "en-US,en;q=0.9",
}
_ADDRESS_RE = re.compile(r'data-email="([^"]+@[^"]+)"')
_ITEM_RE = re.compile(r'(?is)<tr data-msg-id="(\d+)"[^>]*>(.*?)</tr>')
_SUBJECT_RE = re.compile(r'(?is)<td class="subject">(.*?)</td>')
_TIME_RE = re.compile(r'(?is)<td class="time">(.*?)</td>')
_SENDER_RE = re.compile(r'(?is)<td class="sender">(.*?)</td>')
_TAG_RE = re.compile(r"<[^>]*>")


def _strip_tags(raw: str) -> str:
    """去除 HTML 标签与常见实体，用于列表摘要字段"""
    text = _TAG_RE.sub("", raw or "")
    for entity, value in (
        ("&amp;", "&"),
        ("&nbsp;", " "),
        ("&lt;", "<"),
        ("&gt;", ">"),
        ("&quot;", '"'),
        ("&#39;", "'"),
        ("&#039;", "'"),
    ):
        text = text.replace(entity, value)
    return text.strip()


def _sid_from(resp) -> str:
    """从响应 Set-Cookie 中提取 connect.sid 值"""
    for cookie in resp.cookies:
        if cookie.name == "connect.sid":
            return cookie.value
    return ""


def _inbox_html(sid: str) -> str:
    """带会话拉取 /en/inbox"""
    resp = tm_http.get(
        f"{BASE_URL}/en/inbox",
        headers={**_HEADERS, "Referer": f"{BASE_URL}/en"},
        cookies={"connect.sid": sid},
        timeout=20,
    )
    resp.raise_for_status()
    return resp.text


def generate_email(**kwargs) -> EmailInfo:
    """匿名创建 mohmal 邮箱"""
    home = tm_http.get(f"{BASE_URL}/en", headers=_HEADERS, timeout=20)
    home.raise_for_status()

    create = tm_http.post(
        f"{BASE_URL}/en/create/random",
        headers={**_HEADERS, "Referer": f"{BASE_URL}/en"},
        allow_redirects=False,
        timeout=20,
    )
    sid = _sid_from(create)
    if not sid:
        raise ValueError("mohmal: 未获取到会话 Cookie")

    match = _ADDRESS_RE.search(_inbox_html(sid))
    if not match:
        raise ValueError("mohmal: 收件箱页未返回邮箱地址")
    return EmailInfo(channel=CHANNEL, email=match.group(1), _token=sid)


def get_emails(email: str, _token: str = "") -> List[Email]:
    """获取 mohmal 邮件列表并逐封拉取正文"""
    sid = (_token or "").strip()
    if not sid:
        raise ValueError("mohmal: token 为空（缺少会话）")

    html = _inbox_html(sid)
    emails: List[Email] = []
    for match in _ITEM_RE.finditer(html):
        msg_id, row = match.group(1), match.group(2)
        subject = _SUBJECT_RE.search(row)
        time_match = _TIME_RE.search(row)
        sender = _SENDER_RE.search(row)

        body_html = ""
        try:
            detail = tm_http.get(
                f"{BASE_URL}/en/message/{msg_id}",
                headers={**_HEADERS, "Referer": f"{BASE_URL}/en/inbox"},
                cookies={"connect.sid": sid},
                timeout=20,
            )
            if detail.status_code == 200:
                body_html = detail.text
        except Exception:
            # 单封详情失败不影响其余邮件
            pass

        emails.append(
            normalize_email(
                {
                    "id": msg_id,
                    "from": _strip_tags(sender.group(1)) if sender else "",
                    "to": email,
                    "subject": _strip_tags(subject.group(1)) if subject else "",
                    "body": body_html,
                    "date": _strip_tags(time_match.group(1)) if time_match else "",
                },
                email,
            )
        )
    return emails

"""
Livewire2 共享引擎 — txen.de 与 burnermailbox.com 共用的 Laravel Livewire 组件协议。

平台流程：
  1. GET base      → 组件1（x-data 含 "in_app: true"）的 wire:initial-data
                     提供 fingerprint + serverMemo（含 domains）+ CSRF（hidden input）。
  2. POST actions  syncInput user + callMethod setDomain。
  3. POST actions  callMethod create 建箱。
  4. GET mailbox   → 组件2（x-data 含 "id: 0"）的 wire:initial-data。
  5. POST actions  fireEvent syncEmail [email]。
  6. POST app      fireEvent syncEmail + fetchMessages → 初始 messages，
                     合并响应 serverMemo 后作为后续轮询凭据。
收信：POST app fireEvent fetchMessages → serverMemo.data.messages，
      每项 {id,date,subject,sender_email,content}，content 即完整 HTML 正文。

协议坑：
  - wire:initial-data 是 HTML 属性内的 JSON，属性值中的引号转义为 &quot;，
    必须先 HTML 反转义再解析。
  - 服务端对 fingerprint/serverMemo 的 JSON 键序敏感（键序变化触发 500），
    必须用保序 JSON（object_pairs_hook=list 语义）保持页面提取时的字节序。
  - 每次 POST 必须带 x-csrf-token 与 x-livewire: true 头。
  - 组件1 的 memo 在步骤 2/3 间需用响应的 data/checksum/htmlHash 滚动合并。
  - 全程使用浏览器 UA。
"""

import json
import random
import re
from typing import Any, Dict, List, Optional, Tuple

from .. import http as tm_http
from ..html_utils import html_to_text
from ..types import Email

UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"
)

_INITIAL_DATA_RE = re.compile(r'wire:initial-data="([^"]*)"')
_INPUT_TAG_RE = re.compile(r"<input[^>]*>")
_HIDDEN_RE = re.compile(r"""type=(?:"hidden"|'hidden')""")
_VALUE_RE = re.compile('value="([^"]*)"')
_TAG_BOUNDARY_RE = re.compile(r"[ \t\n\r>]")
_RAND = random.SystemRandom()


class Livewire2Site:
    """单站点 URL 集与标签"""

    def __init__(self, label: str, base: str, actions: str, app: str, mailbox: str):
        self.label = label
        self.base = base
        self.actions = actions
        self.app = app
        self.mailbox = mailbox

    def to_json(self) -> Dict[str, str]:
        return {
            "label": self.label,
            "base": self.base,
            "actions": self.actions,
            "app": self.app,
            "mailbox": self.mailbox,
        }

    @classmethod
    def from_json(cls, data: Dict[str, str]) -> "Livewire2Site":
        return cls(
            label=data["label"],
            base=data["base"],
            actions=data["actions"],
            app=data["app"],
            mailbox=data["mailbox"],
        )


def _ord_loads(text: str) -> Any:
    """保序 JSON 解析：对象解析为 dict（Python dict 天然保序），标量/数组标准解析"""
    return json.loads(text)


def _set_cookie_lines(resp) -> List[str]:
    """提取响应中全部 Set-Cookie 行（兼容 urllib3 HTTPHeaderDict 与普通 dict）"""
    raw = getattr(resp, "raw", None)
    headers = getattr(raw, "headers", None)
    if headers is not None and hasattr(headers, "getlist"):
        return headers.getlist("Set-Cookie") or []
    one = resp.headers.get("Set-Cookie")
    return [one] if one else []


def _jar_update(jar: Dict[str, str], resp) -> None:
    """将响应 Set-Cookie 合并进 cookie 罐（只取 name=value，忽略属性）"""
    for line in _set_cookie_lines(resp):
        first = line.split(";")[0]
        if "=" not in first:
            continue
        name, _, value = first.partition("=")
        name = name.strip()
        if name:
            jar[name] = value.strip()


def _jar_header(jar: Dict[str, str]) -> str:
    """cookie 罐转 Cookie 请求头值"""
    return "; ".join(f"{k}={v}" for k, v in jar.items())


def _find_csrf(page: str) -> str:
    """提取首个 hidden input 的 value"""
    for tag in _INPUT_TAG_RE.findall(page):
        if _HIDDEN_RE.search(tag):
            m = _VALUE_RE.search(tag)
            if m:
                import html as _html

                return _html.unescape(m.group(1))
    raise ValueError("livewire2: 页面缺少 CSRF token")


def _find_component(page: str, marker: str) -> str:
    """按 x-data 标记提取组件 wire:initial-data（div 或 main 开标签均可承载）。

    属性顺序不固定（x-data 可能在 wire:initial-data 之后），故扫描整个开标签，
    引号感知地找到开标签结束的 >。
    """
    import html as _html

    i = 0
    while True:
        lt = page.find("<", i)
        if lt < 0:
            break
        pos = lt
        rest = page[pos:]
        boundary = (" ", ">", "\t", "\n", "\r")
        is_div = rest.startswith("<div") and len(rest) > 4 and rest[4] in boundary
        is_main = rest.startswith("<main") and len(rest) > 5 and rest[5] in boundary
        if not is_div and not is_main:
            i = pos + 1
            continue
        end = -1
        quote = ""
        for j in range(pos + 1, len(page)):
            c = page[j]
            if quote:
                if c == quote:
                    quote = ""
                continue
            if c in ('"', "'"):
                quote = c
                continue
            if c == ">":
                end = j
                break
        if end < 0:
            break
        tag = page[pos : end + 1]
        i = end + 1
        if (
            "wire:initial-data" in tag
            and "x-data" in tag
            and marker in tag
        ):
            m = _INITIAL_DATA_RE.search(tag)
            if m:
                return _html.unescape(m.group(1))
    raise ValueError(f"livewire2: 页面缺少 x-data 含 {marker!r} 的组件")


def _get_page(url: str, referer: str, jar: Dict[str, str]) -> str:
    headers = {
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "User-Agent": UA,
    }
    if referer:
        headers["Referer"] = referer
    cookie = _jar_header(jar)
    if cookie:
        headers["Cookie"] = cookie
    resp = tm_http.get(url, headers=headers, timeout=30)
    _jar_update(jar, resp)
    resp.raise_for_status()
    return resp.text


def _post(site: Livewire2Site, url: str, payload: Dict, csrf: str, jar: Dict[str, str]) -> Any:
    """调用 Livewire update 端点（payload 为 dict，json.dumps 保持插入序）"""
    headers = {
        "Content-Type": "application/json",
        "Accept": "text/html, application/json",
        "User-Agent": UA,
        "X-CSRF-TOKEN": csrf,
        "X-Livewire": "true",
    }
    cookie = _jar_header(jar)
    if cookie:
        headers["Cookie"] = cookie
    resp = tm_http.post(url, headers=headers, json=payload, timeout=30)
    _jar_update(jar, resp)
    if resp.status_code < 200 or resp.status_code >= 300:
        raise ValueError(
            f"livewire2({site.label}): HTTP {resp.status_code}: {resp.text[:120]}"
        )
    return resp.json()


def _merge_memo(memo: Dict, resp: Dict) -> None:
    """用响应 serverMemo 滚动合并 data/htmlHash/checksum（保序更新既有键）"""
    rm = resp.get("serverMemo") or {}
    rd = rm.get("data")
    if isinstance(rd, dict):
        md = memo.setdefault("data", {})
        if isinstance(md, dict):
            md.update(rd)
    for key in ("checksum", "htmlHash"):
        if key in rm:
            memo[key] = rm[key]


def _rand_id() -> str:
    chars = "abcdefghijklmnopqrstuvwxyz0123456789"
    return "".join(_RAND.choice(chars) for _ in range(4))


def _rand_local() -> str:
    chars = "abcdefghijklmnopqrstuvwxyz0123456789"
    n = 6 + _RAND.randrange(10)
    return "".join(_RAND.choice(chars) for _ in range(n))


def _sync_input(value: str) -> Dict:
    return {
        "type": "syncInput",
        "payload": {"id": _rand_id(), "name": "user", "value": value},
    }


def _call_method(method: str, params: Optional[List[Any]] = None) -> Dict:
    return {
        "type": "callMethod",
        "payload": {"id": _rand_id(), "method": method, "params": params or []},
    }


def _fire_event(event: str, params: Optional[List[Any]] = None) -> Dict:
    return {
        "type": "fireEvent",
        "payload": {"id": _rand_id(), "event": event, "params": params or []},
    }


def generate_email(site: Livewire2Site, domain: str = "") -> Tuple[str, str]:
    """通用建箱流程，返回 (email, token_json)。

    CDN 间歇性下发缺 user/domain 字段的残缺首页 memo（后续 POST 必 500），
    检测到时重取首页，最多 3 次。
    """
    for _attempt in range(3):
        jar: Dict[str, str] = {}
        page = _get_page(site.base, "", jar)
        csrf = _find_csrf(page)
        comp1_raw = _find_component(page, "in_app: true")
        comp1 = _ord_loads(comp1_raw)
        memo1 = comp1["serverMemo"]
        data = memo1.get("data") or {}
        if all(k in data for k in ("user", "domain", "domains", "email")):
            return _generate_with_page(site, csrf, comp1, jar, domain)
    raise ValueError(f"livewire2({site.label}): 首页组件残缺（连续 3 次）")


def _generate_with_page(
    site: Livewire2Site,
    csrf: str,
    comp1: Dict,
    jar: Dict[str, str],
    domain: str,
) -> Tuple[str, str]:
    fingerprint = comp1["fingerprint"]
    memo1 = comp1["serverMemo"]

    # 域名选择
    if not domain:
        domains = (memo1.get("data") or {}).get("domains") or []
        if domains:
            domain = str(domains[0])
    if not domain:
        raise ValueError(f"livewire2({site.label}): 无可用域名")

    local = _rand_local()

    # 步骤2：syncInput user + setDomain
    payload = {
        "fingerprint": fingerprint,
        "serverMemo": memo1,
        "updates": [_sync_input(local), _call_method("setDomain", [domain])],
    }
    resp1 = _post(site, site.actions, payload, csrf, jar)
    _merge_memo(memo1, resp1)

    # 步骤3：create
    payload["updates"] = [_call_method("create")]
    resp2 = _post(site, site.actions, payload, csrf, jar)
    # 站点每日限额等错误通过 effects.dispatches 报告
    dispatches = (resp2.get("effects") or {}).get("dispatches") or []
    if dispatches:
        d = dispatches[0].get("data") or {}
        if d.get("type") == "error":
            raise ValueError(
                f"livewire2({site.label}): 创建失败: {d.get('message') or '未知错误'}"
            )
    _merge_memo(memo1, resp2)

    email = f"{local}@{domain}"

    # 步骤4：mailbox 页组件2
    mailbox_page = _get_page(site.mailbox, site.base, jar)
    comp2_raw = _find_component(mailbox_page, "id: 0")
    comp2 = _ord_loads(comp2_raw)
    fingerprint2 = comp2["fingerprint"]
    memo2 = comp2["serverMemo"]

    # 步骤5：syncEmail
    payload2 = {
        "fingerprint": fingerprint2,
        "serverMemo": memo2,
        "updates": [_fire_event("syncEmail", [email])],
    }
    _post(site, site.actions, payload2, csrf, jar)

    # 步骤6：syncEmail + fetchMessages（app 组件）
    payload2["updates"] = [
        _fire_event("syncEmail", [email]),
        _fire_event("fetchMessages"),
    ]
    resp5 = _post(site, site.app, payload2, csrf, jar)
    sd = (resp5.get("serverMemo") or {}).get("data") or {}
    if "error" in sd:
        raise ValueError(f"livewire2({site.label}): 同步失败: {sd.get('error')}")

    token_json = json.dumps(
        {
            "site": site.to_json(),
            "csrf": csrf,
            "fingerprint": fingerprint2,
            "serverMemo": memo2,
            "email": email,
            "cookies": jar,
        },
        ensure_ascii=False,
        separators=(",", ":"),
    )
    return email, token_json


def get_emails(token_json: str, email: str) -> List[Email]:
    """通用收信（fetchMessages 轮询，content 即 HTML 正文）"""
    address = (email or "").strip()
    if not address:
        raise ValueError("livewire2: 邮箱地址为空")
    if not (token_json or "").strip():
        raise ValueError("livewire2: token 缺失")

    sess = json.loads(token_json)
    site = Livewire2Site.from_json(sess["site"])
    jar: Dict[str, str] = dict(sess.get("cookies") or {})
    payload = {
        "fingerprint": sess["fingerprint"],
        "serverMemo": sess["serverMemo"],
        "updates": [_fire_event("fetchMessages")],
    }
    resp = _post(site, site.app, payload, sess["csrf"], jar)
    sd = (resp.get("serverMemo") or {}).get("data") or {}
    if "error" in sd:
        return []

    rows = sd.get("messages") or []
    from ..normalize import normalize_email

    emails: List[Email] = []
    for row in rows:
        content = str(row.get("content") or "")
        emails.append(
            normalize_email(
                {
                    "id": str(row.get("id") or ""),
                    "from": str(row.get("sender_email") or ""),
                    "to": address,
                    "subject": str(row.get("subject") or ""),
                    "text": html_to_text(content),
                    "html": content,
                    "date": str(row.get("date") or ""),
                }
            )
        )
    return emails

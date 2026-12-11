"""
txen-de 渠道 — https://txen.de（Livewire2 协议）

多域名动态池（wsym.de/xrap.de/skyrt.de/niede.de 等），
建箱与收信走共享 Livewire2 引擎（见 livewire2.py）。
"""

from typing import List

from ..types import Email, EmailInfo
from . import livewire2

CHANNEL = "txen-de"
_SITE = livewire2.Livewire2Site(
    label="txen-de",
    base="https://txen.de",
    actions="https://txen.de/livewire/message/frontend.actions",
    app="https://txen.de/livewire/message/frontend.app",
    mailbox="https://txen.de/mailbox/",
)


def generate_email(**kwargs) -> EmailInfo:
    """txen.de 建箱（Livewire2 协议）"""
    domain = str(kwargs.get("domain") or "")
    email, token_json = livewire2.generate_email(_SITE, domain=domain)
    return EmailInfo(channel=CHANNEL, email=email, _token=token_json)


def get_emails(email: str, token: str = "") -> List[Email]:
    """txen.de 收信（Livewire2 fetchMessages 轮询）"""
    return livewire2.get_emails(token, email)

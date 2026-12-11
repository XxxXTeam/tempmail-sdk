"""
burnermailbox 渠道 — https://burnermailbox.com（Livewire2 协议）

单域名 temeilo.com，与 txen-de 完全同协议，
建箱与收信走共享 Livewire2 引擎（见 livewire2.py）。
"""

from typing import List

from ..types import Email, EmailInfo
from . import livewire2

CHANNEL = "burnermailbox"
_SITE = livewire2.Livewire2Site(
    label="burnermailbox",
    base="https://burnermailbox.com",
    actions="https://burnermailbox.com/livewire/message/frontend.actions",
    app="https://burnermailbox.com/livewire/message/frontend.app",
    mailbox="https://burnermailbox.com/mailbox/",
)


def generate_email(**kwargs) -> EmailInfo:
    """burnermailbox 建箱（Livewire2 协议）"""
    domain = str(kwargs.get("domain") or "")
    email, token_json = livewire2.generate_email(_SITE, domain=domain)
    return EmailInfo(channel=CHANNEL, email=email, _token=token_json)


def get_emails(email: str, token: str = "") -> List[Email]:
    """burnermailbox 收信（Livewire2 fetchMessages 轮询）"""
    return livewire2.get_emails(token, email)

/*!
 * BurnerMailbox — https://burnermailbox.com（Livewire2 协议）
 *
 * 单域名 temeilo.com，与 txen-de 完全同协议，
 * 建箱与收信走共享 Livewire2 引擎（见 livewire2.rs）。
 * 注意：mailbox 页用 /mailbox（无尾斜杠），/mailbox/ 会经 301/302 跳回首页。
 */

use crate::providers::livewire2;
use crate::types::{Channel, Email, EmailInfo};

const SITE: livewire2::Livewire2Site = livewire2::Livewire2Site {
    label: "burnermailbox",
    base: "https://burnermailbox.com",
    actions: "https://burnermailbox.com/livewire/message/frontend.actions",
    app: "https://burnermailbox.com/livewire/message/frontend.app",
    mailbox: "https://burnermailbox.com/mailbox",
};

/// burnermailbox 建箱（Livewire2 协议）
pub fn generate_email(domain: Option<&str>) -> Result<EmailInfo, String> {
    livewire2::generate_email(&SITE, Channel::Burnermailbox, domain.unwrap_or(""))
}

/// burnermailbox 收信（Livewire2 fetchMessages 轮询）
pub fn get_emails(email: &str, token: Option<&str>) -> Result<Vec<Email>, String> {
    livewire2::get_emails(email, token)
}

/*!
 * Txen.de — https://txen.de（Livewire2 协议）
 *
 * 多域名动态池（wsym.de/xrap.de/skyrt.de/niede.de 等），
 * 建箱与收信走共享 Livewire2 引擎（见 livewire2.rs）。
 */

use crate::providers::livewire2;
use crate::types::{Channel, Email, EmailInfo};

const SITE: livewire2::Livewire2Site = livewire2::Livewire2Site {
    label: "txen-de",
    base: "https://txen.de",
    actions: "https://txen.de/livewire/message/frontend.actions",
    app: "https://txen.de/livewire/message/frontend.app",
    mailbox: "https://txen.de/mailbox/",
};

/// txen.de 建箱（Livewire2 协议）
pub fn generate_email(domain: Option<&str>) -> Result<EmailInfo, String> {
    livewire2::generate_email(&SITE, Channel::TxenDe, domain.unwrap_or(""))
}

/// txen.de 收信（Livewire2 fetchMessages 轮询）
pub fn get_emails(email: &str, token: Option<&str>) -> Result<Vec<Email>, String> {
    livewire2::get_emails(email, token)
}

/*!
 * imail — https://imail.us.cc
 *
 * 创建: POST /v1/inbox（可带 domain）→ address + access_token。
 * 收件: GET /v1/inbox/{address}/messages?full=1&token=...（列表已含 text/html）。
 * 服务支持 imail.us.cc / rerouter.online / agpm.eu.cc / indev.eu.cc 等域名。
 */

use crate::config::{block_on, get_current_ua, http_client};
use crate::normalize::normalize_email;
use crate::types::{Channel, Email, EmailInfo};
use serde_json::{json, Value};

const BASE_URL: &str = "https://imail.us.cc/v1";
const SUPPORTED_DOMAINS: &[&str] = &["imail.us.cc", "rerouter.online", "agpm.eu.cc", "indev.eu.cc"];

/// 判断域名是否在服务公开域名池内
pub fn is_domain_supported(domain: &str) -> bool {
    let d = domain.trim().to_ascii_lowercase();
    SUPPORTED_DOMAINS.contains(&d.as_str())
}

fn encode_component(value: &str) -> String {
    value
        .bytes()
        .map(|b| match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                (b as char).to_string()
            }
            _ => format!("%{b:02X}"),
        })
        .collect()
}

/// 创建邮箱，可选在服务支持的指定域名上生成
pub fn generate_email(domain: Option<&str>) -> Result<EmailInfo, String> {
    block_on(async {
        let mut payload = json!({});
        if let Some(d) = domain.filter(|d| is_domain_supported(d)) {
            payload["domain"] = json!(d);
        }
        let resp = http_client()
            .post(format!("{BASE_URL}/inbox"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("User-Agent", get_current_ua())
            .body(payload.to_string())
            .send()
            .await
            .map_err(|e| format!("imail: 创建请求失败: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("imail: 创建 HTTP {}", resp.status()));
        }
        let data: Value = resp.json().await.map_err(|e| e.to_string())?;
        let address = data["address"].as_str().unwrap_or("");
        let token = data["access_token"].as_str().unwrap_or("");
        if address.is_empty() || token.is_empty() {
            return Err("imail: 无效的创建响应".into());
        }
        Ok(EmailInfo {
            channel: Channel::ImailUsCc,
            email: address.to_string(),
            token: Some(token.to_string()),
            expires_at: None,
            created_at: None,
        })
    })
}

/// 以 full=1 读取邮件列表（含正文）
pub fn get_emails(email: &str, token: &str) -> Result<Vec<Email>, String> {
    block_on(async {
        let endpoint = format!(
            "{BASE_URL}/inbox/{}/messages?full=1&token={}",
            encode_component(email),
            encode_component(token)
        );
        let resp = http_client()
            .get(endpoint)
            .header("Accept", "application/json")
            .header("User-Agent", get_current_ua())
            .send()
            .await
            .map_err(|e| format!("imail: 请求失败: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("imail: HTTP {}", resp.status()));
        }
        let data: Value = resp.json().await.map_err(|e| e.to_string())?;
        let messages = data["messages"].as_array().cloned().unwrap_or_default();
        Ok(messages
            .iter()
            .map(|item| {
                let from = item["from"]
                    .as_str()
                    .filter(|s| !s.is_empty())
                    .or_else(|| item["from_name"].as_str())
                    .unwrap_or("");
                normalize_email(
                    &json!({
                        "id": item["id"].clone(),
                        "from": from,
                        "subject": item["subject"].clone(),
                        "text": item["text"].clone(),
                        "html": item["html"].clone(),
                        "received_at": item["received_at"].clone(),
                        "attachments": item["attachments"].clone(),
                    }),
                    email,
                )
            })
            .collect())
    })
}

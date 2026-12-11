/*!
 * Anonibox — https://anonibox.com
 *
 * 纯 REST，免 key，Bearer token 认证，24h TTL。
 * 创建：POST /api/inbox（body {}）→ 201 {address, domain, token, ...}。
 * 列表：GET /api/inbox/{address-url-encoded}/messages（Bearer token）。
 * 详情：GET /api/inbox/{address-url-encoded}/messages/{id}（html + text 完整正文）。
 * 注意：必须直连 www.anonibox.com 主机 —— anonibox.com 会 307 重定向到 www，
 * 重定向会丢弃 Authorization 头导致 401。
 */

use serde_json::{json, Value};

use crate::config::{block_on, get_current_ua, http_client_no_cookie_jar};
use crate::normalize::normalize_email;
use crate::types::{Channel, Email, EmailInfo};

const BASE_URL: &str = "https://www.anonibox.com/api";

fn auth_headers(token: &str) -> Vec<(&'static str, String)> {
    vec![
        ("Accept", "application/json".to_string()),
        ("Content-Type", "application/json".to_string()),
        ("Authorization", format!("Bearer {token}")),
    ]
}

/// 匿名创建 anonibox 邮箱（24h TTL）
pub fn generate_email() -> Result<EmailInfo, String> {
    block_on(async {
        let resp = http_client_no_cookie_jar()
            .post(format!("{BASE_URL}/inbox"))
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("User-Agent", get_current_ua())
            .body("{}")
            .send()
            .await
            .map_err(|e| format!("anonibox: 创建请求失败: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("anonibox: 创建 HTTP {}", resp.status()));
        }
        let data: Value = resp.json().await.map_err(|e| e.to_string())?;
        let address = data["address"].as_str().unwrap_or("").trim();
        let token = data["token"].as_str().unwrap_or("").trim();
        if address.is_empty() || token.is_empty() {
            return Err("anonibox: 创建响应缺少地址或 token".into());
        }
        Ok(EmailInfo {
            channel: Channel::Anonibox,
            email: address.to_string(),
            token: Some(token.to_string()),
            expires_at: None,
            created_at: None,
        })
    })
}

/// 获取 anonibox 邮件列表并逐封补全正文
pub fn get_emails(email: &str, token: Option<&str>) -> Result<Vec<Email>, String> {
    let address = email.trim();
    if address.is_empty() {
        return Err("anonibox: 邮箱地址为空".into());
    }
    let token = token
        .map(str::trim)
        .filter(|t| !t.is_empty())
        .ok_or("anonibox: token 缺失")?;
    let encoded = urlencode(address);

    block_on(async {
        let client = http_client_no_cookie_jar();
        let mut req = client.get(format!("{BASE_URL}/inbox/{encoded}/messages"));
        for (k, v) in auth_headers(token) {
            req = req.header(k, v);
        }
        let resp = req
            .send()
            .await
            .map_err(|e| format!("anonibox: 列表请求失败: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("anonibox: 列表 HTTP {}", resp.status()));
        }
        let data: Value = resp.json().await.map_err(|e| e.to_string())?;
        let items = data["messages"].as_array().cloned().unwrap_or_default();

        let mut out = Vec::with_capacity(items.len());
        for item in &items {
            let msg_id = item["id"].as_str().unwrap_or("");
            let mut text_body = String::new();
            let mut html_body = String::new();
            /* 详情接口提供 html + text，单封失败时退化为 preview */
            if !msg_id.is_empty() {
                let mut dreq = client.get(format!("{BASE_URL}/inbox/{encoded}/messages/{msg_id}"));
                for (k, v) in auth_headers(token) {
                    dreq = dreq.header(k, v);
                }
                if let Ok(dresp) = dreq.send().await {
                    if dresp.status().is_success() {
                        if let Ok(detail) = dresp.json::<Value>().await {
                            text_body = detail["text"].as_str().unwrap_or("").to_string();
                            html_body = detail["html"].as_str().unwrap_or("").to_string();
                        }
                    }
                }
            }
            let preview = item["preview"].as_str().unwrap_or("");
            out.push(normalize_email(
                &json!({
                    "id": msg_id,
                    "from": item["from"].clone(),
                    "to": address,
                    "subject": item["subject"].clone(),
                    "text": if text_body.is_empty() { preview.to_string() } else { text_body },
                    "html": html_body,
                    "date": item["receivedAt"].clone(),
                }),
                address,
            ));
        }
        Ok(out)
    })
}

/// 最小 URL 编码：保留 RFC 3986 unreserved 字符，其余按 UTF-8 百分号编码
fn urlencode(input: &str) -> String {
    let mut out = String::with_capacity(input.len() * 3);
    for b in input.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

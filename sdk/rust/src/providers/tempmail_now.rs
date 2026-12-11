/*!
 * TempMail.now — https://tempmail.now
 *
 * 站点无正式 API：GET /api/temp_email?duration=30 创建会话并下发 Cookie，
 * 后续 GET /fetch_emails 凭 Cookie 读取整个收件箱（正文为 HTML，列表直接返回）。
 * Cookie 值即读取凭据；使用无 Cookie 罐客户端避免会话串扰。
 */

use std::collections::BTreeMap;

use crate::config::{block_on, get_current_ua, http_client_no_cookie_jar};
use crate::normalize::normalize_email;
use crate::types::{Channel, Email, EmailInfo};
use serde_json::{json, Value};

const BASE_URL: &str = "https://tempmail.now";

fn parse_cookie_header(hdr: &str) -> BTreeMap<String, String> {
    let mut m = BTreeMap::new();
    for part in hdr.split(';') {
        let part = part.trim();
        if part.is_empty() {
            continue;
        }
        if let Some(i) = part.find('=') {
            let k = part[..i].trim();
            let v = part[i + 1..].trim();
            if !k.is_empty() {
                m.insert(k.to_string(), v.to_string());
            }
        }
    }
    m
}

fn cookie_header_from_map(m: &BTreeMap<String, String>) -> String {
    m.iter()
        .map(|(k, v)| format!("{k}={v}"))
        .collect::<Vec<_>>()
        .join("; ")
}

fn merge_set_cookies(hdr: &str, headers: &wreq::header::HeaderMap) -> String {
    let mut m = parse_cookie_header(hdr);
    for val in headers.get_all("set-cookie") {
        let Ok(s) = val.to_str() else {
            continue;
        };
        let first = s.split(';').next().unwrap_or("");
        if let Some(i) = first.find('=') {
            let k = first[..i].trim();
            let v = first[i + 1..].trim();
            if !k.is_empty() {
                m.insert(k.to_string(), v.to_string());
            }
        }
    }
    cookie_header_from_map(&m)
}

/// 创建 30 分钟会话并保存 Cookie
pub fn generate_email() -> Result<EmailInfo, String> {
    block_on(async {
        let resp = http_client_no_cookie_jar()
            .get(format!("{BASE_URL}/api/temp_email?duration=30"))
            .header("Accept", "application/json")
            .header("User-Agent", get_current_ua())
            .send()
            .await
            .map_err(|e| format!("tempmail.now: 创建请求失败: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("tempmail.now: 创建 HTTP {}", resp.status()));
        }
        let cookie = merge_set_cookies("", resp.headers());
        let data: Value = resp.json().await.map_err(|e| e.to_string())?;
        let address = data["email"].as_str().unwrap_or("");
        if address.is_empty() || cookie.is_empty() {
            return Err("tempmail.now: 无效的创建响应".into());
        }
        Ok(EmailInfo {
            channel: Channel::TempmailNow,
            email: address.to_string(),
            token: Some(cookie),
            expires_at: None,
            created_at: None,
        })
    })
}

/// 凭 Cookie 读取收件箱
pub fn get_emails(email: &str, token: &str) -> Result<Vec<Email>, String> {
    block_on(async {
        let resp = http_client_no_cookie_jar()
            .get(format!("{BASE_URL}/fetch_emails"))
            .header("Accept", "application/json")
            .header("Cookie", token)
            .header("User-Agent", get_current_ua())
            .send()
            .await
            .map_err(|e| format!("tempmail.now: 请求失败: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("tempmail.now: HTTP {}", resp.status()));
        }
        let data: Value = resp.json().await.map_err(|e| e.to_string())?;
        let messages = data["emails"].as_array().cloned().unwrap_or_default();
        Ok(messages
            .iter()
            .map(|item| {
                normalize_email(
                    &json!({
                        "id": item["id"].clone(),
                        "from": item["from_address"].clone(),
                        "subject": item["subject"].clone(),
                        "body": item["body"].clone(),
                        "received_at": item["received_at"].clone(),
                        "attachments": item["attachments"].clone(),
                    }),
                    email,
                )
            })
            .collect())
    })
}

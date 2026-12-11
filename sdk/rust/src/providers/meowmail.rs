/*!
 * MeowMail — https://meowmail.in
 *
 * 创建: POST /api/v1/inboxes（body {}，默认域名 catpost.site，TTL 1 小时）→ data.address。
 * 收件: GET /api/v1/inboxes/{address}/emails 列摘要，
 *       逐封 GET /api/v1/emails/{id} 取 text_body + html_body。
 * 读取端点免密钥，地址本身即凭据。
 */

use crate::config::{block_on, get_current_ua, http_client};
use crate::normalize::normalize_email;
use crate::types::{Channel, Email, EmailInfo};
use serde_json::{json, Value};

const BASE_URL: &str = "https://api.meowmail.in/api/v1";

/// GET 请求并解析 JSON
async fn api_get(url: &str) -> Result<Value, String> {
    let resp = http_client()
        .get(url)
        .header("Accept", "application/json")
        .header("User-Agent", get_current_ua())
        .send()
        .await
        .map_err(|e| format!("meowmail: 请求失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("meowmail: HTTP {}", resp.status()));
    }
    resp.json().await.map_err(|e| e.to_string())
}

/// 匿名创建邮箱（默认随机域名）
pub fn generate_email() -> Result<EmailInfo, String> {
    block_on(async {
        let resp = http_client()
            .post(format!("{BASE_URL}/inboxes"))
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("User-Agent", get_current_ua())
            .body("{}")
            .send()
            .await
            .map_err(|e| format!("meowmail: 创建请求失败: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("meowmail: 创建 HTTP {}", resp.status()));
        }
        let data: Value = resp.json().await.map_err(|e| e.to_string())?;
        let address = data["data"]["address"].as_str().unwrap_or("");
        if address.trim().is_empty() {
            return Err("meowmail: 创建响应缺少地址".into());
        }
        Ok(EmailInfo {
            channel: Channel::Meowmail,
            email: address.to_string(),
            token: None,
            expires_at: None,
            created_at: None,
        })
    })
}

/// 获取邮件列表并逐封补全正文
pub fn get_emails(email: &str, _token: Option<&str>) -> Result<Vec<Email>, String> {
    let address = email.trim();
    if address.is_empty() {
        return Err("meowmail: 邮箱地址为空".into());
    }
    block_on(async {
        let data = api_get(&format!("{BASE_URL}/inboxes/{address}/emails")).await?;
        let items = data["data"].as_array().cloned().unwrap_or_default();
        let mut out = Vec::with_capacity(items.len());
        for item in &items {
            let msg_id = item["id"].as_str().unwrap_or("");
            let mut text_body = String::new();
            let mut html_body = String::new();
            /* 详情接口提供 text_body + html_body，单封失败不影响其余 */
            if !msg_id.is_empty() {
                if let Ok(detail) = api_get(&format!("{BASE_URL}/emails/{msg_id}")).await {
                    text_body = detail["data"]["text_body"]
                        .as_str()
                        .unwrap_or("")
                        .to_string();
                    html_body = detail["data"]["html_body"]
                        .as_str()
                        .unwrap_or("")
                        .to_string();
                }
            }
            out.push(normalize_email(
                &json!({
                    "id": msg_id,
                    "from": item["sender"].clone(),
                    "to": item["address"].clone(),
                    "subject": item["subject"].clone(),
                    "text": text_body,
                    "html": html_body,
                    "received_at": item["received_at"].clone(),
                }),
                address,
            ));
        }
        Ok(out)
    })
}

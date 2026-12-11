/*!
 * TempMail.ai — https://www.tempmail.ai
 *
 * 创建: POST /api/v1/accounts → address + password；POST /api/v1/token 换 Bearer。
 * 收件: GET /api/v1/messages 列摘要，GET /api/v1/messages/{id} 取正文（text/html）。
 */

use crate::config::{block_on, get_current_ua, http_client};
use crate::normalize::normalize_email;
use crate::types::{Channel, Email, EmailInfo};
use serde_json::{json, Value};

const BASE_URL: &str = "https://www.tempmail.ai/api/v1";

async fn get_json(url: &str, token: &str) -> Result<Value, String> {
    let resp = http_client()
        .get(url)
        .header("Accept", "application/json")
        .header("Authorization", format!("Bearer {token}"))
        .header("User-Agent", get_current_ua())
        .send()
        .await
        .map_err(|e| format!("tempmail.ai: 请求失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("tempmail.ai: HTTP {}", resp.status()));
    }
    resp.json().await.map_err(|e| e.to_string())
}

/// 创建邮箱并换取读取令牌
pub fn generate_email() -> Result<EmailInfo, String> {
    block_on(async {
        let create = http_client()
            .post(format!("{BASE_URL}/accounts"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("User-Agent", get_current_ua())
            .body("{}")
            .send()
            .await
            .map_err(|e| format!("tempmail.ai: 创建请求失败: {e}"))?;
        if !create.status().is_success() {
            return Err(format!("tempmail.ai: 创建 HTTP {}", create.status()));
        }
        let account: Value = create.json().await.map_err(|e| e.to_string())?;
        let address = account["address"].as_str().unwrap_or("");
        let password = account["password"].as_str().unwrap_or("");
        if address.is_empty() || password.is_empty() {
            return Err("tempmail.ai: 无效的创建响应".into());
        }

        let token_resp = http_client()
            .post(format!("{BASE_URL}/token"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("User-Agent", get_current_ua())
            .body(json!({ "address": address, "password": password }).to_string())
            .send()
            .await
            .map_err(|e| format!("tempmail.ai: 换取令牌请求失败: {e}"))?;
        if !token_resp.status().is_success() {
            return Err(format!("tempmail.ai: 换取令牌 HTTP {}", token_resp.status()));
        }
        let token_data: Value = token_resp.json().await.map_err(|e| e.to_string())?;
        let token = token_data["token"].as_str().unwrap_or("");
        if token.is_empty() {
            return Err("tempmail.ai: 未获取到令牌".into());
        }
        Ok(EmailInfo {
            channel: Channel::TempmailAi,
            email: address.to_string(),
            token: Some(token.to_string()),
            expires_at: account["expires_at"]
                .as_str()
                .and_then(|s| chrono::DateTime::parse_from_rfc3339(s).ok())
                .map(|d| d.timestamp_millis()),
            created_at: None,
        })
    })
}

/// 读取邮件列表并逐封拉取正文
pub fn get_emails(email: &str, token: &str) -> Result<Vec<Email>, String> {
    block_on(async {
        let list = get_json(&format!("{BASE_URL}/messages"), token).await?;
        let items = list["items"].as_array().cloned().unwrap_or_default();
        let mut out = Vec::with_capacity(items.len());
        for item in &items {
            let message_id = item["id"].as_str().unwrap_or("");
            if message_id.is_empty() {
                continue;
            }
            let Ok(raw) =
                get_json(&format!("{BASE_URL}/messages/{message_id}"), token).await
            else {
                continue;
            };
            out.push(normalize_email(
                &json!({
                    "id": raw["id"].clone(),
                    "from": raw["from"].clone(),
                    "subject": raw["subject"].clone(),
                    "text": raw["text"].clone(),
                    "html": raw["html"].clone(),
                    "created_at": raw["created_at"].clone(),
                    "attachments": raw["attachments"].clone(),
                }),
                email,
            ));
        }
        Ok(out)
    })
}

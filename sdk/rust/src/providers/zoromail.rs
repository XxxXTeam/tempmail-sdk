/*!
 * ZoroMail — https://zoromail.com
 *
 * 会话式 JSON API：POST /api.php 携带 op 操作码。
 * 创建 op=generate → email + Bearer token；收件 op=inbox 列摘要，
 * op=message 取正文。需带 Origin/Referer 通过站点来源校验。
 */

use crate::config::{block_on, get_current_ua, http_client};
use crate::normalize::normalize_email;
use crate::types::{Channel, Email, EmailInfo};
use serde_json::{json, Value};

const API_URL: &str = "https://zoromail.com/api.php";

async fn call(payload: Value, token: Option<&str>) -> Result<Value, String> {
    let mut req = http_client()
        .post(API_URL)
        .header("Content-Type", "application/json")
        .header("Accept", "application/json")
        .header("Origin", "https://zoromail.com")
        .header("Referer", "https://zoromail.com/")
        .header("User-Agent", get_current_ua());
    if let Some(t) = token {
        req = req.header("Authorization", format!("Bearer {t}"));
    }
    let resp = req
        .body(payload.to_string())
        .send()
        .await
        .map_err(|e| format!("zoromail: 请求失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("zoromail: HTTP {}", resp.status()));
    }
    let data: Value = resp.json().await.map_err(|e| e.to_string())?;
    if data["ok"].as_bool() != Some(true) {
        return Err("zoromail: 服务返回失败".into());
    }
    Ok(data)
}

/// 创建邮箱，返回的 token 即后续读取凭据
pub fn generate_email() -> Result<EmailInfo, String> {
    block_on(async {
        let data = call(json!({ "op": "generate" }), None).await?;
        let address = data["email"].as_str().unwrap_or("");
        let token = data["token"].as_str().unwrap_or("");
        if address.is_empty() || token.is_empty() {
            return Err("zoromail: 无效的创建响应".into());
        }
        Ok(EmailInfo {
            channel: Channel::Zoromail,
            email: address.to_string(),
            token: Some(token.to_string()),
            expires_at: data["expires_at"]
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
        let inbox = call(json!({ "op": "inbox" }), Some(token)).await?;
        let rows = inbox["messages"].as_array().cloned().unwrap_or_default();
        let mut out = Vec::with_capacity(rows.len());
        for item in &rows {
            let Some(id) = item["id"].as_i64() else {
                continue;
            };
            let Ok(detail) = call(json!({ "op": "message", "id": id }), Some(token)).await else {
                continue;
            };
            out.push(normalize_email(
                &json!({
                    "id": detail["id"].clone(),
                    "from": detail["from"].clone(),
                    "subject": detail["subject"].clone(),
                    "text": detail["body_text"].clone(),
                    "html": detail["body_html"].clone(),
                    "received_at": detail["received_at"].clone(),
                    "attachments": detail["attachments"].clone(),
                }),
                email,
            ));
        }
        Ok(out)
    })
}

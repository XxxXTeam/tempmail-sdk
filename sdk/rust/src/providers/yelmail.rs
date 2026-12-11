/*!
 * YelMail — https://yelmail.com
 *
 * 创建: POST /api/v1/inboxes（匿名）→ data.inbox{id,address,expiresAt} + data.token。
 * 收件: GET /api/v1/inboxes/{id}/messages（X-Inbox-Token 头）列摘要，
 *       逐封 GET /api/v1/messages/{id} 取正文。
 * 令牌内部保存为 "inboxID|token" 组合。
 */

use crate::config::{block_on, get_current_ua, http_client};
use crate::normalize::normalize_email;
use crate::types::{Channel, Email, EmailInfo};
use serde_json::{json, Value};

const BASE_URL: &str = "https://yelmail.com/api/v1";

fn iso_to_millis(value: Option<&Value>) -> Option<i64> {
    value
        .and_then(Value::as_str)
        .and_then(|s| chrono::DateTime::parse_from_rfc3339(s).ok())
        .map(|d| d.timestamp_millis())
}

async fn api_get(url: &str, inbox_token: &str) -> Result<Value, String> {
    let resp = http_client()
        .get(url)
        .header("Accept", "application/json")
        .header("X-Inbox-Token", inbox_token)
        .header("User-Agent", get_current_ua())
        .send()
        .await
        .map_err(|e| format!("yelmail: 请求失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("yelmail: HTTP {}", resp.status()));
    }
    resp.json().await.map_err(|e| e.to_string())
}

/// 匿名创建收件箱，返回地址与读取令牌
pub fn generate_email() -> Result<EmailInfo, String> {
    block_on(async {
        let resp = http_client()
            .post(format!("{BASE_URL}/inboxes"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("User-Agent", get_current_ua())
            .body("{}")
            .send()
            .await
            .map_err(|e| format!("yelmail: 创建请求失败: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("yelmail: 创建 HTTP {}", resp.status()));
        }
        let data: Value = resp.json().await.map_err(|e| e.to_string())?;
        let token = data["data"]["token"].as_str().unwrap_or("");
        let inbox = &data["data"]["inbox"];
        let address = inbox["address"].as_str().unwrap_or("");
        let id = inbox["id"].as_str().unwrap_or("");
        if token.is_empty() || address.is_empty() || id.is_empty() {
            return Err("yelmail: 无效的创建响应".into());
        }
        Ok(EmailInfo {
            channel: Channel::Yelmail,
            email: address.to_string(),
            token: Some(format!("{id}|{token}")),
            expires_at: iso_to_millis(inbox.get("expiresAt")),
            created_at: None,
        })
    })
}

/// 读取摘要列表并逐封拉取正文
pub fn get_emails(email: &str, token: &str) -> Result<Vec<Email>, String> {
    let (inbox_id, inbox_token) = token
        .split_once('|')
        .filter(|(a, b)| !a.is_empty() && !b.is_empty())
        .ok_or("yelmail: 无效的会话令牌")?;
    block_on(async {
        let data = api_get(
            &format!("{BASE_URL}/inboxes/{inbox_id}/messages"),
            inbox_token,
        )
        .await?;
        let items = data["data"]["items"].as_array().cloned().unwrap_or_default();
        let mut out = Vec::with_capacity(items.len());
        for item in &items {
            let message_id = item["id"].as_str().unwrap_or("");
            if message_id.is_empty() {
                continue;
            }
            let Ok(detail) = api_get(&format!("{BASE_URL}/messages/{message_id}"), inbox_token).await
            else {
                continue;
            };
            let detail = &detail["data"];
            let sender = detail["from"]["address"]
                .as_str()
                .filter(|s| !s.is_empty())
                .or_else(|| detail["from"].as_str())
                .unwrap_or("");
            out.push(normalize_email(
                &json!({
                    "id": detail["id"].clone(),
                    "from": sender,
                    "subject": detail["subject"].clone(),
                    "text": detail["text"].clone(),
                    "html": detail["html"].clone(),
                    "date": detail["receivedAt"].clone(),
                    "attachments": detail["attachments"].clone(),
                }),
                email,
            ));
        }
        Ok(out)
    })
}

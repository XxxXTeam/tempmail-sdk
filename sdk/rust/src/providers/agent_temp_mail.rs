/*!
 * Agent Temp Mail — https://agent-temp-mail.com
 *
 * 创建: POST /v1/bootstrap → address + Ed25519 私钥（PKCS8 base64url）。
 * 收件: 私钥作为 Bearer 令牌调用 POST /v1/easy 工具接口：
 *       list_messages 列摘要，get_message 取正文（仅纯文本）。
 */

use crate::config::{block_on, get_current_ua, http_client};
use crate::normalize::normalize_email;
use crate::types::{Channel, Email, EmailInfo};
use serde_json::{json, Value};

const BASE_URL: &str = "https://agent-temp-mail.com";

async fn easy_call(token: &str, tool: &str, arguments: Value) -> Result<Value, String> {
    let payload = json!({ "tool": tool, "arguments": arguments });
    let resp = http_client()
        .post(format!("{BASE_URL}/v1/easy"))
        .header("Content-Type", "application/json")
        .header("Accept", "application/json")
        .header("Authorization", format!("Bearer {token}"))
        .header("User-Agent", get_current_ua())
        .body(payload.to_string())
        .send()
        .await
        .map_err(|e| format!("agent-temp-mail: 请求失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("agent-temp-mail: HTTP {}", resp.status()));
    }
    let data: Value = resp.json().await.map_err(|e| e.to_string())?;
    if data["result"].is_null() {
        return Err("agent-temp-mail: 无效的响应".into());
    }
    Ok(data["result"].clone())
}

/// 创建密钥派生地址，私钥即读取凭据
pub fn generate_email() -> Result<EmailInfo, String> {
    block_on(async {
        let resp = http_client()
            .post(format!("{BASE_URL}/v1/bootstrap"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("User-Agent", get_current_ua())
            .body("{}")
            .send()
            .await
            .map_err(|e| format!("agent-temp-mail: 创建请求失败: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("agent-temp-mail: 创建 HTTP {}", resp.status()));
        }
        let data: Value = resp.json().await.map_err(|e| e.to_string())?;
        let address = data["address"].as_str().unwrap_or("");
        let key = data["private_key_pkcs8"].as_str().unwrap_or("");
        if address.is_empty() || key.is_empty() {
            return Err("agent-temp-mail: 无效的创建响应".into());
        }
        Ok(EmailInfo {
            channel: Channel::AgentTempMail,
            email: address.to_string(),
            token: Some(key.to_string()),
            expires_at: None,
            created_at: None,
        })
    })
}

/// 列出消息并逐封读取正文
pub fn get_emails(email: &str, token: &str) -> Result<Vec<Email>, String> {
    block_on(async {
        let page = easy_call(token, "list_messages", json!({})).await?;
        let messages = page["messages"].as_array().cloned().unwrap_or_default();
        let mut out = Vec::with_capacity(messages.len());
        for item in &messages {
            let message_id = item["id"].as_str().unwrap_or("");
            if message_id.is_empty() {
                continue;
            }
            let Ok(raw) = easy_call(token, "get_message", json!({ "message_id": message_id })).await
            else {
                continue;
            };
            out.push(normalize_email(
                &json!({
                    "id": raw["id"].clone(),
                    "from": raw["sender"].clone(),
                    "subject": raw["subject"].clone(),
                    "text": raw["text"].clone(),
                    "received_at": raw["received_at"].clone(),
                }),
                email,
            ));
        }
        Ok(out)
    })
}

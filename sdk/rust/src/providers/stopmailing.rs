/*!
 * StopMailing — https://stopmailing.net
 *
 * 创建: POST /api/emails（匿名，默认 10 分钟 TTL）→ email.address。
 * 收件: GET /api/emails/{address}/messages 列摘要（含 body），
 *       逐封 GET /api/emails/{address}/messages/{id} 取 body + body_html。
 * 地址本身即读取凭据，token 可为空。
 *
 * 注意：服务端 JSON 字符串内存在未转义控制字符（裸换行），
 * serde_json 严格解析会失败，必须先做字符串内控制字符转义净化。
 */

use crate::config::{block_on, get_current_ua, http_client};
use crate::normalize::normalize_email;
use crate::types::{Channel, Email, EmailInfo};
use serde_json::{json, Value};

const BASE_URL: &str = "https://stopmailing.net/api";

/// 将 JSON 字符串字面量内的裸控制字符转义，修复服务端非法 JSON。
/// 仅在字符串内部生效，并跳过已转义序列（反斜杠后的字符原样保留）。
fn sanitize_json(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len() + 16);
    let mut in_string = false;
    let mut escaped = false;
    for ch in raw.chars() {
        if in_string {
            if escaped {
                escaped = false;
                out.push(ch);
                continue;
            }
            match ch {
                '\\' => {
                    escaped = true;
                    out.push(ch);
                }
                '"' => {
                    in_string = false;
                    out.push(ch);
                }
                '\n' => out.push_str("\\n"),
                '\r' => out.push_str("\\r"),
                '\t' => out.push_str("\\t"),
                _ => out.push(ch),
            }
            continue;
        }
        if ch == '"' {
            in_string = true;
        }
        out.push(ch);
    }
    out
}

/// GET 请求并解析净化后的 JSON
async fn api_get(path: &str) -> Result<Value, String> {
    let resp = http_client()
        .get(format!("{BASE_URL}{path}"))
        .header("Accept", "application/json")
        .header("User-Agent", get_current_ua())
        .send()
        .await
        .map_err(|e| format!("stopmailing: 请求失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("stopmailing: HTTP {}", resp.status()));
    }
    let text = resp.text().await.map_err(|e| e.to_string())?;
    serde_json::from_str(&sanitize_json(&text)).map_err(|e| format!("stopmailing: 解析失败: {e}"))
}

/// 创建邮箱：地址本身即读取凭据
pub fn generate_email() -> Result<EmailInfo, String> {
    block_on(async {
        let resp = http_client()
            .post(format!("{BASE_URL}/emails"))
            .header("Accept", "application/json")
            .header("User-Agent", get_current_ua())
            .send()
            .await
            .map_err(|e| format!("stopmailing: 创建请求失败: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("stopmailing: 创建 HTTP {}", resp.status()));
        }
        let text = resp.text().await.map_err(|e| e.to_string())?;
        let data: Value = serde_json::from_str(&sanitize_json(&text))
            .map_err(|e| format!("stopmailing: 创建响应解析失败: {e}"))?;
        let address = data["email"]["address"].as_str().unwrap_or("");
        if address.trim().is_empty() {
            return Err("stopmailing: 创建响应缺少地址".into());
        }
        Ok(EmailInfo {
            channel: Channel::Stopmailing,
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
        return Err("stopmailing: 邮箱地址为空".into());
    }
    block_on(async {
        let listing = api_get(&format!("/emails/{address}/messages")).await?;
        let items = listing["messages"].as_array().cloned().unwrap_or_default();
        let mut out = Vec::with_capacity(items.len());
        for item in &items {
            let msg_id = item["id"].as_str().unwrap_or("");
            let mut body_text = item["body"].as_str().unwrap_or("").to_string();
            let mut body_html = String::new();
            /* 详情接口提供 text + html 双版本，单封失败不影响其余 */
            if !msg_id.is_empty() {
                if let Ok(detail) = api_get(&format!("/emails/{address}/messages/{msg_id}")).await {
                    let body = detail["body"].as_str().unwrap_or("");
                    if !body.trim().is_empty() {
                        body_text = body.to_string();
                    }
                    body_html = detail["body_html"].as_str().unwrap_or("").to_string();
                }
            }
            out.push(normalize_email(
                &json!({
                    "id": msg_id,
                    "from": item["from"].clone(),
                    "to": item["to"].clone(),
                    "subject": item["subject"].clone(),
                    "body": body_text,
                    "html": body_html,
                    "date": item["date"].clone(),
                }),
                address,
            ));
        }
        Ok(out)
    })
}

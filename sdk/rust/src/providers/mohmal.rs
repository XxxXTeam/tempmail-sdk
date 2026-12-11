/*!
 * Mohmal — https://www.mohmal.com
 *
 * 会话型（connect.sid Cookie）：
 * 创建: GET /en 建初始会话 → POST /en/create/random（不跟随 302）拿 connect.sid
 *       → GET /en/inbox 解析 data-email="xxx@yyy"。
 * 收件: GET /en/inbox 解析 <tr data-msg-id="N"> 的 subject/time/sender 三列，
 *       逐封 GET /en/message/{id} 取完整 HTML 正文。
 * 会话隔离：无 Cookie 罐客户端 + 请求级显式 Cookie 头，读取时携带 token 中的会话。
 */

use std::collections::BTreeMap;

use regex::Regex;
use serde_json::json;

use crate::config::{block_on, get_current_ua, http_client_no_cookie_jar};
use crate::normalize::normalize_email;
use crate::types::{Channel, Email, EmailInfo};

const BASE_URL: &str = "https://www.mohmal.com";

/// 解析 Cookie 请求头为键值对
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

/// 将 Set-Cookie 响应头合并进 Cookie 请求头值
fn merge_set_cookies(prev: &str, headers: &wreq::header::HeaderMap) -> String {
    let mut m = parse_cookie_header(prev);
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
    m.iter()
        .map(|(k, v)| format!("{k}={v}"))
        .collect::<Vec<_>>()
        .join("; ")
}

/// 去除 HTML 标签与常见实体，用于列表摘要字段
fn strip_tags(raw: &str) -> String {
    let tag_re = Regex::new(r"<[^>]*>").unwrap_or_else(|_| Regex::new(r"$^").unwrap());
    let text = tag_re.replace_all(raw, "");
    text.replace("&amp;", "&")
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#039;", "'")
        .trim()
        .to_string()
}

/// mohmal 页面请求的通用浏览器头
fn page_headers(referer: &str) -> Vec<(&'static str, String)> {
    let mut h: Vec<(&'static str, String)> = vec![
        (
            "Accept",
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8".to_string(),
        ),
        ("Accept-Language", "en-US,en;q=0.9".to_string()),
        ("User-Agent", get_current_ua().to_string()),
    ];
    if !referer.is_empty() {
        h.push(("Referer", referer.to_string()));
    }
    h
}

/// 带会话拉取 /en/inbox 原始 HTML
async fn fetch_inbox(cookie: &str) -> Result<String, String> {
    let mut req = http_client_no_cookie_jar()
        .get(format!("{BASE_URL}/en/inbox"))
        .header("Cookie", cookie);
    for (k, v) in page_headers(&format!("{BASE_URL}/en")) {
        req = req.header(k, v);
    }
    let resp = req
        .send()
        .await
        .map_err(|e| format!("mohmal inbox: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("mohmal inbox: {}", resp.status()));
    }
    resp.text().await.map_err(|e| e.to_string())
}

/// 匿名创建 mohmal 邮箱：首页建会话 → create/random 分配地址
pub fn generate_email() -> Result<EmailInfo, String> {
    block_on(async {
        let client = http_client_no_cookie_jar();

        /* 1. 首页建立初始会话 */
        let mut req = client.get(format!("{BASE_URL}/en"));
        for (k, v) in page_headers("") {
            req = req.header(k, v);
        }
        let home = req
            .send()
            .await
            .map_err(|e| format!("mohmal 首页: {e}"))?;
        if !home.status().is_success() {
            return Err(format!("mohmal 首页: {}", home.status()));
        }
        let headers = home.headers().clone();
        let mut cookie = merge_set_cookies("", &headers);

        /* 2. 不跟随 302，从响应头收集 connect.sid */
        let no_redirect = wreq::Client::builder()
            .redirect(wreq::redirect::Policy::none())
            .build()
            .map_err(|e| format!("mohmal client: {e}"))?;
        let mut req2 = no_redirect.post(format!("{BASE_URL}/en/create/random"));
        for (k, v) in page_headers(&format!("{BASE_URL}/en")) {
            req2 = req2.header(k, v);
        }
        if !cookie.is_empty() {
            req2 = req2.header("Cookie", &cookie);
        }
        let create = req2
            .send()
            .await
            .map_err(|e| format!("mohmal 创建邮箱: {e}"))?;
        let create_headers = create.headers().clone();
        cookie = merge_set_cookies(&cookie, &create_headers);
        if cookie.is_empty() {
            return Err("mohmal: 未获取到会话 Cookie".into());
        }

        /* 3. 收件箱页解析邮箱地址 */
        let html = fetch_inbox(&cookie).await?;
        let address_re = Regex::new(r#"data-email="([^"]+@[^"]+)""#)
            .map_err(|e| format!("mohmal regex: {e}"))?;
        let address = address_re
            .captures(&html)
            .and_then(|c| c.get(1))
            .map(|m| m.as_str().to_string())
            .unwrap_or_default();
        if address.is_empty() {
            return Err("mohmal: 收件箱页未返回邮箱地址".into());
        }

        Ok(EmailInfo {
            channel: Channel::Mohmal,
            email: address,
            token: Some(cookie),
            expires_at: None,
            created_at: None,
        })
    })
}

/// 获取邮件列表并逐封拉取正文
pub fn get_emails(email: &str, token: Option<&str>) -> Result<Vec<Email>, String> {
    let cookie = token.unwrap_or("").trim();
    if cookie.is_empty() {
        return Err("mohmal: token 为空（缺少会话）".into());
    }
    block_on(async {
        let html = fetch_inbox(cookie).await?;
        let item_re = Regex::new(r#"(?is)<tr data-msg-id="(\d+)"[^>]*>(.*?)</tr>"#)
            .map_err(|e| format!("mohmal regex: {e}"))?;
        let subject_re =
            Regex::new(r#"(?is)<td class="subject">(.*?)</td>"#).map_err(|e| e.to_string())?;
        let time_re =
            Regex::new(r#"(?is)<td class="time">(.*?)</td>"#).map_err(|e| e.to_string())?;
        let sender_re =
            Regex::new(r#"(?is)<td class="sender">(.*?)</td>"#).map_err(|e| e.to_string())?;

        let mut out = Vec::new();
        for cap in item_re.captures_iter(&html) {
            let msg_id = cap.get(1).map(|m| m.as_str()).unwrap_or("");
            let row = cap.get(2).map(|m| m.as_str()).unwrap_or("");
            let subject = subject_re
                .captures(row)
                .and_then(|c| c.get(1))
                .map(|m| strip_tags(m.as_str()))
                .unwrap_or_default();
            let date = time_re
                .captures(row)
                .and_then(|c| c.get(1))
                .map(|m| strip_tags(m.as_str()))
                .unwrap_or_default();
            let from = sender_re
                .captures(row)
                .and_then(|c| c.get(1))
                .map(|m| strip_tags(m.as_str()))
                .unwrap_or_default();

            /* 单封详情失败不影响其余邮件 */
            let mut body_html = String::new();
            let mut req = http_client_no_cookie_jar()
                .get(format!("{BASE_URL}/en/message/{msg_id}"))
                .header("Cookie", cookie);
            for (k, v) in page_headers(&format!("{BASE_URL}/en/inbox")) {
                req = req.header(k, v);
            }
            if let Ok(resp) = req.send().await {
                if resp.status().is_success() {
                    if let Ok(text) = resp.text().await {
                        body_html = text;
                    }
                }
            }

            out.push(normalize_email(
                &json!({
                    "id": msg_id,
                    "from": from,
                    "to": email,
                    "subject": subject,
                    "body": body_html,
                    "date": date,
                }),
                email,
            ));
        }
        Ok(out)
    })
}

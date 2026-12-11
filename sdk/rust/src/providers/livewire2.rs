/*!
 * Livewire2 共享引擎 — txen.de 与 burnermailbox.com 共用的 Laravel Livewire 组件协议。
 *
 * 平台流程：
 *   1. GET base      → 组件1（x-data 含 "in_app: true"）的 wire:initial-data
 *                      提供 fingerprint + serverMemo（含 domains）+ CSRF（hidden input）。
 *   2. POST actions  syncInput user + callMethod setDomain。
 *   3. POST actions  callMethod create 建箱。
 *   4. GET mailbox   → 组件2（x-data 含 "id: 0"）的 wire:initial-data。
 *   5. POST actions  fireEvent syncEmail [email]。
 *   6. POST app      fireEvent syncEmail + fetchMessages → 初始 messages，
 *                      合并响应 serverMemo 后作为后续轮询凭据。
 * 收信：POST app fireEvent fetchMessages → serverMemo.data.messages，
 *       每项 {id,date,subject,sender_email,content}，content 即完整 HTML 正文。
 *
 * 协议坑：
 *   - wire:initial-data 是 HTML 属性内的 JSON，属性值中的引号转义为 &quot;，
 *     必须先 HTML 反转义再解析。
 *   - 服务端对 fingerprint/serverMemo 的 JSON 键序敏感（键序变化触发 500），
 *     依赖 serde_json 的 preserve_order feature 保持页面提取时的键序。
 *   - 每次 POST 必须带 x-csrf-token 与 x-livewire: true 头。
 *   - 组件1 的 memo 在步骤 2/3 间需用响应的 data/checksum/htmlHash 滚动合并。
 *   - 全程使用浏览器 UA；会话 cookie 手动维护并存 token（无 Cookie 罐客户端）。
 */

use std::collections::BTreeMap;

use regex::Regex;
use serde_json::{json, Value};

use crate::config::{block_on, http_client_no_cookie_jar};
use crate::normalize::normalize_email;
use crate::types::{Channel, Email, EmailInfo};

pub const LIVEWIRE2_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36";

/// 单站点 URL 集与标签
#[derive(Clone, Copy)]
pub struct Livewire2Site {
    pub label: &'static str,
    pub base: &'static str,
    pub actions: &'static str,
    pub app: &'static str,
    pub mailbox: &'static str,
}

/// 轮询所需会话凭据（序列化为 token JSON）
#[derive(serde::Serialize, serde::Deserialize)]
struct Livewire2Session {
    site: String,
    csrf: String,
    fingerprint: Value,
    #[serde(rename = "serverMemo")]
    server_memo: Value,
    email: String,
    /// Cookie 请求头（"k=v; k2=v2"），419 校验必需，按邮箱隔离
    cookies: String,
}

/// 把 Set-Cookie 响应头合并进 cookie 罐
fn jar_update(jar: &mut BTreeMap<String, String>, headers: &wreq::header::HeaderMap) {
    for val in headers.get_all("set-cookie") {
        let Ok(s) = val.to_str() else {
            continue;
        };
        let first = s.split(';').next().unwrap_or("");
        if let Some(i) = first.find('=') {
            let k = first[..i].trim();
            let v = first[i + 1..].trim();
            if !k.is_empty() {
                jar.insert(k.to_string(), v.to_string());
            }
        }
    }
}

/// cookie 罐转 Cookie 请求头值
fn jar_header(jar: &BTreeMap<String, String>) -> String {
    jar.iter()
        .map(|(k, v)| format!("{k}={v}"))
        .collect::<Vec<_>>()
        .join("; ")
}

/// HTML 实体反转义（属性值中的 JSON 引号转义为 &quot;）
fn html_unescape(raw: &str) -> String {
    raw.replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
}

/// 提取首个 hidden input 的 value 作为 CSRF token
fn find_csrf(page: &str) -> Result<String, String> {
    let input_re = Regex::new(r"<input[^>]*>").map_err(|e| e.to_string())?;
    let hidden_re = Regex::new(r#"type=(?:"hidden"|'hidden')"#).map_err(|e| e.to_string())?;
    let value_re = Regex::new(r#"value="([^"]*)""#).map_err(|e| e.to_string())?;
    for tag in input_re.find_iter(page) {
        let t = tag.as_str();
        if hidden_re.is_match(t) {
            if let Some(m) = value_re.captures(t) {
                return Ok(html_unescape(&m[1]));
            }
        }
    }
    Err("livewire2: 页面缺少 CSRF token".into())
}

/// 按 x-data 标记提取组件 wire:initial-data（div 或 main 开标签均可承载）。
/// 属性顺序不固定（x-data 可能在 wire:initial-data 之后），故扫描整个开标签，
/// 引号感知地找到开标签结束的 >。
fn find_component(page: &str, marker: &str) -> Result<Value, String> {
    let initial_re = Regex::new(r#"wire:initial-data="([^"]*)""#).map_err(|e| e.to_string())?;
    let bytes = page.as_bytes();
    let mut i = 0usize;
    while i < bytes.len() {
        let Some(off) = page[i..].find('<') else {
            break;
        };
        let pos = i + off;
        let rest = &page[pos..];
        let is_div = rest.starts_with("<div")
            && rest
                .as_bytes()
                .get(4)
                .map(|c| matches!(c, b' ' | b'>' | b'\t' | b'\n' | b'\r'))
                .unwrap_or(false);
        let is_main = rest.starts_with("<main")
            && rest
                .as_bytes()
                .get(5)
                .map(|c| matches!(c, b' ' | b'>' | b'\t' | b'\n' | b'\r'))
                .unwrap_or(false);
        if !is_div && !is_main {
            i = pos + 1;
            continue;
        }
        /* 引号感知地找到开标签结束的 > */
        let mut end = None;
        let mut quote: u8 = 0;
        for (j, &c) in bytes.iter().enumerate().skip(pos + 1) {
            if quote != 0 {
                if c == quote {
                    quote = 0;
                }
                continue;
            }
            if c == b'"' || c == b'\'' {
                quote = c;
                continue;
            }
            if c == b'>' {
                end = Some(j);
                break;
            }
        }
        let Some(end) = end else { break };
        let tag = &page[pos..=end];
        i = end + 1;
        if tag.contains("wire:initial-data") && tag.contains("x-data") && tag.contains(marker) {
            if let Some(m) = initial_re.captures(tag) {
                let raw = html_unescape(&m[1]);
                return serde_json::from_str(&raw)
                    .map_err(|e| format!("livewire2: 组件 JSON 解析失败: {e}"));
            }
        }
    }
    Err(format!("livewire2: 页面缺少 x-data 含 {marker:?} 的组件"))
}

/// GET 页面（自动合并会话 cookie）
async fn get_page(
    url: &str,
    referer: Option<&str>,
    jar: &mut BTreeMap<String, String>,
) -> Result<String, String> {
    let mut req = http_client_no_cookie_jar()
        .get(url)
        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .header("Accept-Language", "en-US,en;q=0.9")
        .header("Upgrade-Insecure-Requests", "1")
        .header("Sec-Fetch-Dest", "document")
        .header("Sec-Fetch-Mode", "navigate")
        .header("Sec-Fetch-Site", if referer.is_some() { "same-origin" } else { "none" })
        .header("Sec-Fetch-User", "?1")
        .header("User-Agent", LIVEWIRE2_UA);
    if let Some(r) = referer {
        req = req.header("Referer", r);
    }
    let cookie = jar_header(jar);
    if !cookie.is_empty() {
        req = req.header("Cookie", cookie);
    }
    let resp = req.send().await.map_err(|e| format!("livewire2 GET {url}: {e}"))?;
    jar_update(jar, resp.headers());
    if !resp.status().is_success() {
        return Err(format!("livewire2: GET {url} HTTP {}", resp.status()));
    }
    resp.text().await.map_err(|e| e.to_string())
}

/// POST Livewire update 端点（payload 由 serde_json 序列化，键序依赖 preserve_order）
async fn post(
    site: &Livewire2Site,
    url: &str,
    payload: &Value,
    csrf: &str,
    jar: &mut BTreeMap<String, String>,
) -> Result<Value, String> {
    let mut req = http_client_no_cookie_jar()
        .post(url)
        .header("Content-Type", "application/json")
        .header("Accept", "text/html, application/json")
        .header("User-Agent", LIVEWIRE2_UA)
        .header("X-CSRF-TOKEN", csrf)
        .header("X-Livewire", "true")
        .body(payload.to_string());
    let cookie = jar_header(jar);
    if !cookie.is_empty() {
        req = req.header("Cookie", cookie);
    }
    let resp = req.send().await.map_err(|e| format!("livewire2({}): {e}", site.label))?;
    jar_update(jar, resp.headers());
    let status = resp.status();
    let raw = resp.text().await.map_err(|e| e.to_string())?;
    if !status.is_success() {
        return Err(format!(
            "livewire2({}): HTTP {status}: {}",
            site.label,
            raw.chars().take(120).collect::<String>()
        ));
    }
    serde_json::from_str(&raw).map_err(|e| format!("livewire2({}): 响应解析失败: {e}", site.label))
}

/// 用响应 serverMemo 滚动合并 data/htmlHash/checksum（保序更新既有键）
fn merge_memo(memo: &mut Value, resp: &Value) {
    let rm = &resp["serverMemo"];
    if let (Some(md), Some(rd)) = (
        memo.get_mut("data").and_then(|v| v.as_object_mut()),
        rm.get("data").and_then(|v| v.as_object()),
    ) {
        for (k, v) in rd {
            md.insert(k.clone(), v.clone());
        }
    }
    for key in ["checksum", "htmlHash"] {
        if let Some(v) = rm.get(key) {
            if let Some(obj) = memo.as_object_mut() {
                obj.insert(key.to_string(), v.clone());
            }
        }
    }
}

/// 全局随机序列，保证同一请求内 update id 唯一
static RAND_SEQ: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

/// 生成 4 位随机小写字母数字 id
fn rand_id() -> String {
    use std::time::{SystemTime, UNIX_EPOCH};
    let seed = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos() as u64)
        .unwrap_or(0);
    let chars = b"abcdefghijklmnopqrstuvwxyz0123456789";
    let mut x = seed
        ^ (seed >> 17)
        ^ (seed << 13)
        ^ RAND_SEQ.fetch_add(0x9e3779b97f4a7c15, std::sync::atomic::Ordering::Relaxed);
    let mut s = String::with_capacity(4);
    for _ in 0..4 {
        s.push(chars[(x % chars.len() as u64) as usize] as char);
        x = x.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        x ^= x >> 33;
    }
    s
}

/// 生成 6-15 位随机本地名
fn rand_local() -> String {
    use std::time::{SystemTime, UNIX_EPOCH};
    let seed = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos() as u64)
        .unwrap_or(1);
    let chars = b"abcdefghijklmnopqrstuvwxyz0123456789";
    let mut x = seed;
    let n = 6 + (x % 10) as usize;
    let mut s = String::with_capacity(n);
    for _ in 0..n {
        x = x.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        x ^= x >> 33;
        s.push(chars[(x % chars.len() as u64) as usize] as char);
    }
    s
}

fn sync_input(value: &str) -> Value {
    json!({"type": "syncInput", "payload": {"id": rand_id(), "name": "user", "value": value}})
}

fn call_method(method: &str, params: Value) -> Value {
    json!({"type": "callMethod", "payload": {"id": rand_id(), "method": method, "params": params}})
}

fn fire_event(event: &str, params: Value) -> Value {
    json!({"type": "fireEvent", "payload": {"id": rand_id(), "event": event, "params": params}})
}

/// 通用建箱流程，返回 EmailInfo（token 内嵌会话 JSON）
pub fn generate_email(
    site: &Livewire2Site,
    channel: Channel,
    domain: &str,
) -> Result<EmailInfo, String> {
    block_on(async {
        /* CDN 间歇性下发缺 user/domain 字段的残缺首页 memo（后续 POST 必 500），
         * 检测到时重取首页，最多 3 次 */
        for _attempt in 0..3 {
            let mut jar: BTreeMap<String, String> = BTreeMap::new();
            let page = get_page(site.base, None, &mut jar).await?;
            let csrf = find_csrf(&page)?;
            let comp1 = find_component(&page, "in_app: true")?;
            let data = &comp1["serverMemo"]["data"];
            let complete = ["user", "domain", "domains", "email"]
                .iter()
                .all(|k| data.get(k).is_some());
            if complete {
                return generate_with_page(site, channel, domain, &csrf, comp1, jar).await;
            }
        }
        Err(format!("livewire2({}): 首页组件残缺（连续 3 次）", site.label))
    })
}

/* 基于已取首页执行建箱 6 步 */
async fn generate_with_page(
    site: &Livewire2Site,
    channel: Channel,
    domain: &str,
    csrf: &str,
    comp1: Value,
    mut jar: BTreeMap<String, String>,
) -> Result<EmailInfo, String> {
    let fingerprint = comp1["fingerprint"].clone();
    let mut memo1 = comp1["serverMemo"].clone();

    /* 域名选择 */
    let mut domain = domain.trim().to_string();
    if domain.is_empty() {
        if let Some(d) = memo1["data"]["domains"]
            .as_array()
            .and_then(|a| a.first())
            .and_then(|v| v.as_str())
        {
            domain = d.to_string();
        }
    }
    if domain.is_empty() {
        return Err(format!("livewire2({}): 无可用域名", site.label));
    }

    let local = rand_local();

    /* 步骤2：syncInput user + setDomain */
    let mut payload = json!({
        "fingerprint": fingerprint,
        "serverMemo": memo1,
        "updates": [sync_input(&local), call_method("setDomain", json!([domain]))],
    });
    let resp1 = post(site, site.actions, &payload, csrf, &mut jar).await?;
    merge_memo(&mut memo1, &resp1);
    payload["serverMemo"] = memo1.clone();

    /* 步骤3：create */
    payload["updates"] = json!([call_method("create", json!([]))]);
    let resp2 = post(site, site.actions, &payload, csrf, &mut jar).await?;
    /* 站点每日限额等错误通过 effects.dispatches 报告 */
    if let Some(d) = resp2["effects"]["dispatches"]
        .as_array()
        .and_then(|a| a.first())
        .and_then(|d| d.get("data"))
    {
        if d["type"].as_str() == Some("error") {
            return Err(format!(
                "livewire2({}): 创建失败: {}",
                site.label,
                d["message"].as_str().unwrap_or("未知错误")
            ));
        }
    }
    merge_memo(&mut memo1, &resp2);

    let email = format!("{local}@{domain}");

    /* 步骤4：mailbox 页组件2 */
    let mailbox_page = get_page(site.mailbox, Some(site.base), &mut jar).await?;
    let comp2 = find_component(&mailbox_page, "id: 0")?;
    let fingerprint2 = comp2["fingerprint"].clone();
    let mut memo2 = comp2["serverMemo"].clone();

    /* 步骤5：syncEmail */
    let mut payload2 = json!({
        "fingerprint": fingerprint2,
        "serverMemo": memo2,
        "updates": [fire_event("syncEmail", json!([email]))],
    });
    post(site, site.actions, &payload2, csrf, &mut jar).await?;

    /* 步骤6：syncEmail + fetchMessages（app 组件） */
    payload2["updates"] = json!([
        fire_event("syncEmail", json!([email])),
        fire_event("fetchMessages", json!([])),
    ]);
    let resp5 = post(site, site.app, &payload2, csrf, &mut jar).await?;
    if let Some(err) = resp5["serverMemo"]["data"].get("error") {
        return Err(format!(
            "livewire2({}): 同步失败: {}",
            site.label,
            err.as_str().unwrap_or("未知错误")
        ));
    }
    merge_memo(&mut memo2, &resp5);

    let token = serde_json::to_string(&Livewire2Session {
        site: site.label.to_string(),
        csrf: csrf.to_string(),
        fingerprint: fingerprint2,
        server_memo: memo2,
        email: email.clone(),
        cookies: jar_header(&jar),
    })
    .map_err(|e| e.to_string())?;

    Ok(EmailInfo {
        channel,
        email,
        token: Some(token),
        expires_at: None,
        created_at: None,
    })
}

/// 由 label 还原静态站点配置
pub fn site_by_label(label: &str) -> Option<Livewire2Site> {
    match label {
        "txen-de" => Some(Livewire2Site {
            label: "txen-de",
            base: "https://txen.de",
            actions: "https://txen.de/livewire/message/frontend.actions",
            app: "https://txen.de/livewire/message/frontend.app",
            mailbox: "https://txen.de/mailbox/",
        }),
        "burnermailbox" => Some(Livewire2Site {
            label: "burnermailbox",
            base: "https://burnermailbox.com",
            actions: "https://burnermailbox.com/livewire/message/frontend.actions",
            app: "https://burnermailbox.com/livewire/message/frontend.app",
            mailbox: "https://burnermailbox.com/mailbox",
        }),
        _ => None,
    }
}

/// 通用收信（fetchMessages 轮询，content 即 HTML 正文）
pub fn get_emails(email: &str, token: Option<&str>) -> Result<Vec<Email>, String> {
    let address = email.trim();
    if address.is_empty() {
        return Err("livewire2: 邮箱地址为空".into());
    }
    let token = token
        .map(str::trim)
        .filter(|t| !t.is_empty())
        .ok_or("livewire2: token 缺失")?;
    let sess: Livewire2Session =
        serde_json::from_str(token).map_err(|e| format!("livewire2: token 解析失败: {e}"))?;
    let site = site_by_label(&sess.site).ok_or("livewire2: 未知站点")?;

    block_on(async {
        let mut jar: BTreeMap<String, String> = BTreeMap::new();
        for part in sess.cookies.split(';') {
            let part = part.trim();
            if part.is_empty() {
                continue;
            }
            if let Some(i) = part.find('=') {
                jar.insert(part[..i].trim().to_string(), part[i + 1..].trim().to_string());
            }
        }
        let payload = json!({
            "fingerprint": sess.fingerprint,
            "serverMemo": sess.server_memo,
            "updates": [fire_event("fetchMessages", json!([]))],
        });
        let resp = post(&site, site.app, &payload, &sess.csrf, &mut jar).await?;
        let sd = &resp["serverMemo"]["data"];
        if sd.get("error").is_some() {
            return Ok(Vec::new());
        }
        let rows = sd["messages"].as_array().cloned().unwrap_or_default();
        let mut out = Vec::with_capacity(rows.len());
        for row in &rows {
            let content = row["content"].as_str().unwrap_or("");
            out.push(normalize_email(
                &json!({
                    "id": row["id"].clone(),
                    "from": row["sender_email"].clone(),
                    "to": address,
                    "subject": row["subject"].clone(),
                    "html": content,
                    "date": row["date"].clone(),
                }),
                address,
            ));
        }
        Ok(out)
    })
}

import { InternalEmailInfo, Email, Channel } from "../types";
import { normalizeEmail } from "../normalize";
import { fetchWithTimeout } from "../retry";

/*
 * stopmailing（stopmailing.net）临时邮箱渠道。
 * 匿名 POST /api/emails 创建地址（默认 10 分钟 TTL），
 * 列表 GET /api/emails/{address}/messages 返回摘要（含 text body），
 * 详情 GET /api/emails/{address}/messages/{id} 返回 body + body_html。
 * 注意：服务端 JSON 字符串内存在未转义控制字符（裸换行），解析前需净化。
 */
const CHANNEL: Channel = "stopmailing";
const API_BASE = "https://stopmailing.net/api";
const HEADERS = {
  Accept: "application/json",
  "User-Agent":
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36",
};

/**
 * 将 JSON 字符串字面量内的裸控制字符转义为合法转义序列。
 * 仅在字符串内部生效，并跳过已转义序列（反斜杠后的字符原样保留）。
 */
function sanitizeJson(raw: string): string {
  let out = "";
  let inString = false;
  let escaped = false;
  for (const ch of raw) {
    if (inString) {
      if (escaped) {
        escaped = false;
        out += ch;
        continue;
      }
      if (ch === "\\") {
        escaped = true;
        out += ch;
        continue;
      }
      if (ch === '"') {
        inString = false;
        out += ch;
        continue;
      }
      if (ch === "\n") {
        out += "\\n";
        continue;
      }
      if (ch === "\r") {
        out += "\\r";
        continue;
      }
      if (ch === "\t") {
        out += "\\t";
        continue;
      }
      out += ch;
      continue;
    }
    if (ch === '"') inString = true;
    out += ch;
  }
  return out;
}

/** GET 请求并解析净化后的 JSON */
async function apiGet(path: string): Promise<any> {
  const response = await fetchWithTimeout(`${API_BASE}${path}`, {
    method: "GET",
    headers: HEADERS,
  });
  if (!response.ok) throw new Error(`stopmailing: ${response.status}`);
  return JSON.parse(sanitizeJson(await response.text()));
}

export async function generateEmail(
  channel: Channel = CHANNEL,
): Promise<InternalEmailInfo> {
  const response = await fetchWithTimeout(`${API_BASE}/emails`, {
    method: "POST",
    headers: HEADERS,
  });
  if (!response.ok)
    throw new Error(`stopmailing generate: ${response.status}`);
  const data = JSON.parse(sanitizeJson(await response.text()));
  const address = String(data?.email?.address || "").trim();
  if (!address) throw new Error("stopmailing: 创建响应缺少地址");
  return { channel, email: address, token: "" };
}

export async function getEmails(
  email: string,
  _token: string = "",
): Promise<Email[]> {
  const address = (email || "").trim();
  if (!address) throw new Error("stopmailing: 邮箱地址为空");

  const listing = await apiGet(`/emails/${address}/messages`);
  const items = Array.isArray(listing?.messages) ? listing.messages : [];

  const emails: Email[] = [];
  for (const item of items) {
    const id = String(item?.id ?? "").trim();
    let text = String(item?.body || "");
    let html = "";
    /* 详情接口提供 text + html 双版本，单封失败不影响其余 */
    if (id) {
      try {
        const detail = await apiGet(`/emails/${address}/messages/${id}`);
        const body = String(detail?.body || "");
        if (body.trim()) text = body;
        html = String(detail?.body_html || "");
      } catch {
        /* 单封详情失败不影响其余邮件 */
      }
    }
    emails.push(
      normalizeEmail(
        {
          id,
          from: item?.from || "",
          to: item?.to || address,
          subject: item?.subject || "",
          body: text,
          html,
          date: item?.date || item?.received_at || "",
        },
        address,
      ),
    );
  }
  return emails;
}

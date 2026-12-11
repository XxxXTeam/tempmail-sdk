import { Email, Channel, InternalEmailInfo } from "../types";
import { normalizeEmail } from "../normalize";
import { fetchWithTimeout } from "../retry";

/*
 * anonibox（anonibox.com）临时邮箱渠道，纯 REST + Bearer token，24h TTL。
 * 创建：POST /api/inbox（body {}）→ 201 {address, domain, token, ...}。
 * 列表：GET /api/inbox/{address-url-encoded}/messages（Bearer token）。
 * 详情：GET /api/inbox/{address-url-encoded}/messages/{id}（html + text 完整正文）。
 * 注意：必须直连 www.anonibox.com 主机 —— anonibox.com 会 307 重定向到 www，
 * 重定向会丢弃 Authorization 头导致 401。
 */
const CHANNEL: Channel = "anonibox";
const BASE_URL = "https://www.anonibox.com/api";
const JSON_HEADERS: Record<string, string> = {
  Accept: "application/json",
  "Content-Type": "application/json",
};

function authHeaders(token: string): Record<string, string> {
  return { ...JSON_HEADERS, Authorization: `Bearer ${token}` };
}

export async function generateEmail(): Promise<InternalEmailInfo> {
  const resp = await fetchWithTimeout(`${BASE_URL}/inbox`, {
    method: "POST",
    headers: JSON_HEADERS,
    body: "{}",
  });
  if (!resp.ok) {
    throw new Error(`anonibox: HTTP ${resp.status}`);
  }
  const data = (await resp.json()) as Record<string, any>;
  const address = String(data.address || "").trim();
  const token = String(data.token || "").trim();
  if (!address || !token) {
    throw new Error("anonibox: 创建响应缺少地址或 token");
  }
  return { channel: CHANNEL, email: address, token };
}

export async function getEmails(email: string, token: string): Promise<Email[]> {
  const address = (email || "").trim();
  if (!address) throw new Error("anonibox: 邮箱地址为空");
  if (!(token || "").trim()) throw new Error("anonibox: token 缺失");

  const encoded = encodeURIComponent(address);
  const resp = await fetchWithTimeout(
    `${BASE_URL}/inbox/${encoded}/messages`,
    { headers: authHeaders(token) },
  );
  if (!resp.ok) {
    throw new Error(`anonibox: HTTP ${resp.status}`);
  }
  const listing = ((await resp.json()) as any).messages || [];

  const emails: Email[] = [];
  for (const item of listing) {
    const msgId = String(item.id || "");
    let textBody = "";
    let htmlBody = "";
    if (msgId) {
      try {
        const detailResp = await fetchWithTimeout(
          `${BASE_URL}/inbox/${encoded}/messages/${msgId}`,
          { headers: authHeaders(token) },
        );
        if (detailResp.ok) {
          const detail = (await detailResp.json()) as Record<string, any>;
          textBody = String(detail.text || "");
          htmlBody = String(detail.html || "");
        }
      } catch {
        /* 详情失败时退化为 preview */
      }
    }
    emails.push(
      normalizeEmail(
        {
          id: msgId,
          from: String(item.from || ""),
          to: address,
          subject: String(item.subject || ""),
          text: textBody || String(item.preview || ""),
          html: htmlBody,
          date: String(item.receivedAt || ""),
        },
        address,
      ),
    );
  }
  return emails;
}

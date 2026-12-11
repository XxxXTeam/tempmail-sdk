import { InternalEmailInfo, Email, Channel } from "../types";
import { normalizeEmail } from "../normalize";
import { fetchWithTimeout } from "../retry";

/*
 * tempmail.now（tempmail.now）临时邮箱渠道。
 * 站点无正式 API：GET /api/temp_email 创建会话并下发 Cookie，后续 GET /fetch_emails
 * 凭 Cookie 读取整个收件箱（正文为 HTML，直接在列表返回）。
 * Cookie 值即读取凭据，token 内部保存完整 Cookie 请求头。
 */
const CHANNEL: Channel = "tempmail-now";
const BASE_URL = "https://tempmail.now";

/** 从 Set-Cookie 响应头提取 cookie 行（Node 下 Headers 可能有 getSetCookie） */
function setCookieLines(headers: Headers): string[] {
  const h = headers as Headers & { getSetCookie?: () => string[] };
  if (typeof h.getSetCookie === "function") {
    return h.getSetCookie();
  }
  const one = headers.get("set-cookie");
  return one ? [one] : [];
}

/** 将 Set-Cookie 合并为 Cookie 请求头值 */
function mergeCookieHeader(prev: string, headers: Headers): string {
  const map = new Map<string, string>();
  if (prev) {
    for (const part of prev.split(";")) {
      const eq = part.indexOf("=");
      if (eq <= 0) continue;
      map.set(part.slice(0, eq).trim(), part.slice(eq + 1).trim());
    }
  }
  for (const line of setCookieLines(headers)) {
    const first = line.split(";")[0] ?? "";
    const eq = first.indexOf("=");
    if (eq <= 0) continue;
    map.set(first.slice(0, eq).trim(), first.slice(eq + 1).trim());
  }
  return [...map.entries()].map(([k, v]) => `${k}=${v}`).join("; ");
}

export async function generateEmail(
  channel: Channel = CHANNEL,
): Promise<InternalEmailInfo> {
  const response = await fetchWithTimeout(
    `${BASE_URL}/api/temp_email?duration=30`,
    { method: "GET", headers: { Accept: "application/json" } },
  );
  if (!response.ok)
    throw new Error(`tempmail.now generate: ${response.status}`);
  const data = await response.json();
  const address = String(data?.email || "").trim();
  const cookie = mergeCookieHeader("", response.headers);
  if (!address || !cookie) throw new Error("tempmail.now: 无效的创建响应");
  return { channel, email: address, token: cookie };
}

export async function getEmails(
  email: string,
  token: string,
): Promise<Email[]> {
  const response = await fetchWithTimeout(`${BASE_URL}/fetch_emails`, {
    method: "GET",
    headers: { Accept: "application/json", Cookie: token },
  });
  if (!response.ok) throw new Error(`tempmail.now fetch: ${response.status}`);
  const data = await response.json();
  const items = Array.isArray(data?.emails) ? data.emails : [];

  return items.map((m: any) =>
    normalizeEmail(
      {
        id: m?.id,
        from: m?.from_address || "",
        subject: m?.subject || "",
        body: m?.body || "",
        received_at: m?.received_at || "",
        attachments: m?.attachments,
      },
      email,
    ),
  );
}

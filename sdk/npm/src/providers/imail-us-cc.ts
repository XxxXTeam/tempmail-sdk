import { InternalEmailInfo, Email, Channel } from "../types";
import { normalizeEmail } from "../normalize";
import { fetchWithTimeout } from "../retry";

/*
 * imail（imail.us.cc）临时邮箱渠道。
 * POST /v1/inbox 匿名创建并返回 access_token，读取时以 ?token= 鉴权；
 * 消息列表带 full=1 直接返回 text/html 正文。
 * 服务同时支持 rerouter.online / agpm.eu.cc / indev.eu.cc 等域名。
 */
const CHANNEL: Channel = "imail-us-cc";
const BASE_URL = "https://imail.us.cc/v1";
const SUPPORTED_DOMAINS = [
  "imail.us.cc",
  "rerouter.online",
  "agpm.eu.cc",
  "indev.eu.cc",
];

/** 判断域名是否在服务公开域名池内 */
export function isDomainSupported(domain: string): boolean {
  return SUPPORTED_DOMAINS.includes(String(domain || "").trim().toLowerCase());
}

export async function generateEmail(
  domain?: string | null,
): Promise<InternalEmailInfo> {
  const payload: Record<string, unknown> = {};
  if (domain && isDomainSupported(domain)) payload.domain = domain;

  const response = await fetchWithTimeout(`${BASE_URL}/inbox`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Accept: "application/json" },
    body: JSON.stringify(payload),
  });
  if (!response.ok) throw new Error(`imail generate: ${response.status}`);
  const data = await response.json();
  const address = String(data?.address || "").trim();
  const token = String(data?.access_token || "").trim();
  if (!address || !token) throw new Error("imail: 无效的创建响应");
  return { channel: CHANNEL, email: address, token };
}

export async function getEmails(
  email: string,
  token: string,
): Promise<Email[]> {
  const endpoint =
    `${BASE_URL}/inbox/${encodeURIComponent(email)}/messages` +
    `?full=1&token=${encodeURIComponent(token)}`;
  const response = await fetchWithTimeout(endpoint, {
    method: "GET",
    headers: { Accept: "application/json" },
  });
  if (!response.ok) throw new Error(`imail messages: ${response.status}`);
  const data = await response.json();
  const items = Array.isArray(data?.messages) ? data.messages : [];

  return items.map((m: any) =>
    normalizeEmail(
      {
        id: m?.id,
        from: m?.from || m?.from_name || "",
        subject: m?.subject || "",
        text: m?.text || "",
        html: m?.html || "",
        received_at: m?.received_at || "",
        attachments: m?.attachments,
      },
      email,
    ),
  );
}

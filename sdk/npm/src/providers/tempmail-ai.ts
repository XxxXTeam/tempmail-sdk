import { InternalEmailInfo, Email, Channel } from "../types";
import { normalizeEmail } from "../normalize";
import { fetchWithTimeout } from "../retry";

/*
 * tempmail.ai（tempmail.ai）临时邮箱渠道。
 * 匿名 POST /accounts 创建邮箱与密码，POST /token 换取 Bearer 令牌，
 * GET /messages 列摘要、GET /messages/{id} 取正文（含 text/html 与附件）。
 */
const CHANNEL: Channel = "tempmail-ai";
const BASE_URL = "https://www.tempmail.ai/api/v1";

export async function generateEmail(
  channel: Channel = CHANNEL,
): Promise<InternalEmailInfo> {
  const createResponse = await fetchWithTimeout(`${BASE_URL}/accounts`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Accept: "application/json" },
    body: "{}",
  });
  if (!createResponse.ok)
    throw new Error(`tempmail.ai generate: ${createResponse.status}`);
  const account = await createResponse.json();
  const address = String(account?.address || "").trim();
  const password = String(account?.password || "").trim();
  if (!address || !password) throw new Error("tempmail.ai: 无效的创建响应");

  const tokenResponse = await fetchWithTimeout(`${BASE_URL}/token`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Accept: "application/json" },
    body: JSON.stringify({ address, password }),
  });
  if (!tokenResponse.ok)
    throw new Error(`tempmail.ai token: ${tokenResponse.status}`);
  const tokenData = await tokenResponse.json();
  const token = String(tokenData?.token || "").trim();
  if (!token) throw new Error("tempmail.ai: 未获取到令牌");

  return { channel, email: address, token, expiresAt: account?.expires_at };
}

async function getMessageDetail(
  token: string,
  messageId: string,
): Promise<any> {
  const response = await fetchWithTimeout(
    `${BASE_URL}/messages/${encodeURIComponent(messageId)}`,
    {
      method: "GET",
      headers: { Accept: "application/json", Authorization: `Bearer ${token}` },
    },
  );
  if (!response.ok)
    throw new Error(`tempmail.ai message: ${response.status}`);
  return response.json();
}

export async function getEmails(
  email: string,
  token: string,
): Promise<Email[]> {
  const response = await fetchWithTimeout(`${BASE_URL}/messages`, {
    method: "GET",
    headers: { Accept: "application/json", Authorization: `Bearer ${token}` },
  });
  if (!response.ok)
    throw new Error(`tempmail.ai messages: ${response.status}`);
  const data = await response.json();
  const items = Array.isArray(data?.items) ? data.items : [];

  const emails: Email[] = [];
  for (const item of items) {
    const id = String(item?.id || "").trim();
    if (!id) continue;
    try {
      const raw = await getMessageDetail(token, id);
      emails.push(
        normalizeEmail(
          {
            id: raw?.id || id,
            from: raw?.from || "",
            subject: raw?.subject || "",
            text: raw?.text || "",
            html: raw?.html || "",
            created_at: raw?.created_at || "",
            attachments: raw?.attachments,
          },
          email,
        ),
      );
    } catch {
      continue;
    }
  }
  return emails;
}

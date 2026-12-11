import { InternalEmailInfo, Email, Channel } from "../types";
import { normalizeEmail } from "../normalize";
import { fetchWithTimeout } from "../retry";

/*
 * yelmail（yelmail.com）临时邮箱渠道。
 * 匿名 POST /inboxes 即得地址与一次性 token，token 通过 X-Inbox-Token 头读取该收件箱；
 * 列表只返回摘要，正文需逐封 GET /messages/{id}。
 */
const CHANNEL: Channel = "yelmail";
const API_BASE = "https://yelmail.com/api/v1";

export async function generateEmail(
  channel: Channel = CHANNEL,
): Promise<InternalEmailInfo> {
  const response = await fetchWithTimeout(`${API_BASE}/inboxes`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Accept: "application/json" },
    body: "{}",
  });
  if (!response.ok) throw new Error(`yelmail generate: ${response.status}`);
  const data = await response.json();
  const inbox = data?.data?.inbox || {};
  const token = String(data?.data?.token || "").trim();
  const address = String(inbox.address || "").trim();
  const id = String(inbox.id || "").trim();
  if (!address || !token || !id) throw new Error("yelmail: 无效的创建响应");
  return {
    channel,
    email: address,
    token: `${id}|${token}`,
    expiresAt: inbox.expiresAt,
  };
}

async function getMessageDetail(
  inboxToken: string,
  messageId: string,
): Promise<any> {
  const response = await fetchWithTimeout(
    `${API_BASE}/messages/${encodeURIComponent(messageId)}`,
    {
      method: "GET",
      headers: { Accept: "application/json", "X-Inbox-Token": inboxToken },
    },
  );
  if (!response.ok) throw new Error(`yelmail message: ${response.status}`);
  const data = await response.json();
  return data?.data || null;
}

export async function getEmails(
  email: string,
  token: string,
): Promise<Email[]> {
  const parts = (token || "").split("|");
  if (parts.length !== 2 || !parts[0] || !parts[1])
    throw new Error("yelmail: 无效的会话令牌");
  const [inboxId, inboxToken] = parts;

  const response = await fetchWithTimeout(
    `${API_BASE}/inboxes/${encodeURIComponent(inboxId)}/messages`,
    { method: "GET", headers: { Accept: "application/json", "X-Inbox-Token": inboxToken } },
  );
  if (!response.ok) throw new Error(`yelmail messages: ${response.status}`);
  const data = await response.json();
  const items = Array.isArray(data?.data?.items) ? data.data.items : [];

  const emails: Email[] = [];
  for (const item of items) {
    const id = String(item?.id || "").trim();
    if (!id) continue;
    try {
      const detail = await getMessageDetail(inboxToken, id);
      if (!detail) continue;
      emails.push(
        normalizeEmail(
          {
            id: detail.id || id,
            from: detail?.from?.address || "",
            subject: detail.subject || "",
            text: detail.text || "",
            html: detail.html || "",
            date: detail.receivedAt || "",
            attachments: detail.attachments,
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

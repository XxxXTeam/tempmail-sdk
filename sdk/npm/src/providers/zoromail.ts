import { InternalEmailInfo, Email, Channel } from "../types";
import { normalizeEmail } from "../normalize";
import { fetchWithTimeout } from "../retry";

/*
 * zoromail（zoromail.com）临时邮箱渠道。
 * 会话式 JSON API：POST api.php 携带 op 操作码，创建返回 Bearer 令牌，
 * 读列表用 op=inbox，读正文用 op=message；需带 Origin/Referer 通过站点来源校验。
 */
const CHANNEL: Channel = "zoromail";
const API_URL = "https://zoromail.com/api.php";

async function call(
  payload: Record<string, unknown>,
  token: string,
): Promise<any> {
  const response = await fetchWithTimeout(API_URL, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Accept: "application/json",
      Origin: "https://zoromail.com",
      Referer: "https://zoromail.com/",
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: JSON.stringify(payload),
  });
  if (!response.ok) throw new Error(`zoromail: ${response.status}`);
  const data = await response.json();
  if (!data?.ok) throw new Error("zoromail: 服务返回失败");
  return data;
}

export async function generateEmail(
  channel: Channel = CHANNEL,
): Promise<InternalEmailInfo> {
  const data = await call({ op: "generate" }, "");
  const address = String(data?.email || "").trim();
  const token = String(data?.token || "").trim();
  if (!address || !token) throw new Error("zoromail: 无效的创建响应");
  return {
    channel,
    email: address,
    token,
    expiresAt: data?.expires_at,
  };
}

export async function getEmails(
  email: string,
  token: string,
): Promise<Email[]> {
  const inbox = await call({ op: "inbox" }, token);
  const rows = Array.isArray(inbox?.messages) ? inbox.messages : [];

  const emails: Email[] = [];
  for (const item of rows) {
    const id = Number(item?.id);
    if (!Number.isFinite(id)) continue;
    try {
      const detail = await call({ op: "message", id }, token);
      emails.push(
        normalizeEmail(
          {
            id: detail?.id ?? id,
            from: detail?.from || "",
            subject: detail?.subject || "",
            text: detail?.body_text || "",
            html: detail?.body_html || "",
            received_at: detail?.received_at || "",
            attachments: detail?.attachments,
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

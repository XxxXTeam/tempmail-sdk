import { InternalEmailInfo, Email, Channel } from "../types";
import { normalizeEmail } from "../normalize";
import { fetchWithTimeout } from "../retry";

/*
 * agent-temp-mail（agent-temp-mail.com）临时邮箱渠道。
 * POST /v1/bootstrap 返回地址与 Ed25519 私钥（PKCS8 base64url），
 * 私钥作为 Bearer 令牌调用 /v1/easy 工具接口读取邮件；正文只提供纯文本。
 */
const CHANNEL: Channel = "agent-temp-mail";
const BASE_URL = "https://agent-temp-mail.com";

export async function generateEmail(
  channel: Channel = CHANNEL,
): Promise<InternalEmailInfo> {
  const response = await fetchWithTimeout(`${BASE_URL}/v1/bootstrap`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Accept: "application/json" },
    body: "{}",
  });
  if (!response.ok)
    throw new Error(`agent-temp-mail generate: ${response.status}`);
  const data = await response.json();
  const address = String(data?.address || "").trim();
  const key = String(data?.private_key_pkcs8 || "").trim();
  if (!address || !key) throw new Error("agent-temp-mail: 无效的创建响应");
  return { channel, email: address, token: key };
}

/** 调用 /v1/easy 工具接口并返回 result 原始数据 */
async function easyCall(
  token: string,
  tool: string,
  args: Record<string, unknown>,
): Promise<any> {
  const response = await fetchWithTimeout(`${BASE_URL}/v1/easy`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Accept: "application/json",
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify({ tool, arguments: args }),
  });
  if (!response.ok)
    throw new Error(`agent-temp-mail easy: ${response.status}`);
  const data = await response.json();
  if (!data?.result) throw new Error("agent-temp-mail: 无效的响应");
  return data.result;
}

export async function getEmails(
  email: string,
  token: string,
): Promise<Email[]> {
  const page = await easyCall(token, "list_messages", {});
  const items = Array.isArray(page?.messages) ? page.messages : [];

  const emails: Email[] = [];
  for (const item of items) {
    const id = String(item?.id || "").trim();
    if (!id) continue;
    try {
      const raw = await easyCall(token, "get_message", { message_id: id });
      emails.push(
        normalizeEmail(
          {
            id: raw?.id || id,
            from: raw?.sender || "",
            subject: raw?.subject || "",
            text: raw?.text || "",
            received_at: raw?.received_at || "",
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

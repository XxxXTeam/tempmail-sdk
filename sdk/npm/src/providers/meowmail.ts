import { InternalEmailInfo, Email, Channel } from "../types";
import { normalizeEmail } from "../normalize";
import { fetchWithTimeout } from "../retry";

/*
 * meowmail（meowmail.in）临时邮箱渠道。
 * POST /api/v1/inboxes（body {}）匿名创建（默认域名 catpost.site，TTL 1 小时），
 * 列表 GET /api/v1/inboxes/{address}/emails 仅摘要，
 * 详情 GET /api/v1/emails/{id} 返回 text_body + html_body。
 * 读取端点免密钥，地址本身即凭据。
 */
const CHANNEL: Channel = "meowmail";
const API_BASE = "https://api.meowmail.in/api/v1";
const HEADERS = {
  Accept: "application/json",
  "Content-Type": "application/json",
  "User-Agent":
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36",
};

export async function generateEmail(
  channel: Channel = CHANNEL,
): Promise<InternalEmailInfo> {
  const response = await fetchWithTimeout(`${API_BASE}/inboxes`, {
    method: "POST",
    headers: HEADERS,
    body: "{}",
  });
  if (!response.ok) throw new Error(`meowmail generate: ${response.status}`);
  const data = await response.json();
  const address = String(data?.data?.address || "").trim();
  if (!address) throw new Error("meowmail: 创建响应缺少地址");
  return { channel, email: address, token: "" };
}

export async function getEmails(
  email: string,
  _token: string = "",
): Promise<Email[]> {
  const address = (email || "").trim();
  if (!address) throw new Error("meowmail: 邮箱地址为空");

  const response = await fetchWithTimeout(
    `${API_BASE}/inboxes/${address}/emails`,
    { method: "GET", headers: HEADERS },
  );
  if (!response.ok) throw new Error(`meowmail messages: ${response.status}`);
  const data = await response.json();
  const items = Array.isArray(data?.data) ? data.data : [];

  const emails: Email[] = [];
  for (const item of items) {
    const id = String(item?.id ?? "").trim();
    let text = "";
    let html = "";
    /* 详情接口提供 text_body + html_body，单封失败不影响其余 */
    if (id) {
      try {
        const detail = await fetchWithTimeout(`${API_BASE}/emails/${id}`, {
          method: "GET",
          headers: HEADERS,
        });
        if (detail.ok) {
          const detailData = (await detail.json())?.data || {};
          text = String(detailData.text_body || "");
          html = String(detailData.html_body || "");
        }
      } catch {
        /* 单封详情失败不影响其余邮件 */
      }
    }
    emails.push(
      normalizeEmail(
        {
          id,
          from: item?.sender || "",
          to: item?.address || address,
          subject: item?.subject || "",
          body: text,
          html,
          received_at: item?.received_at || "",
        },
        address,
      ),
    );
  }
  return emails;
}

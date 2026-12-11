import { InternalEmailInfo, Email, Channel } from "../types";
import { normalizeEmail } from "../normalize";
import { fetchWithTimeout } from "../retry";

/*
 * mohmal（mohmal.com）临时邮箱渠道，会话型（connect.sid）。
 * 创建：GET /en 建初始会话 → POST /en/create/random（不跟随 302）收集
 * connect.sid → GET /en/inbox 解析 data-email="xxx@yyy" 得到地址。
 * 收件：GET /en/inbox 解析 <tr data-msg-id="N"> 的 subject/time/sender 三列，
 * 逐封 GET /en/message/{id} 取完整 HTML 正文。
 * 会话隔离：不依赖共享 Cookie 罐，读取时显式携带 token 中的 Cookie。
 */
const CHANNEL: Channel = "mohmal";
const BASE_URL = "https://www.mohmal.com";

const ADDRESS_RE = /data-email="([^"]+@[^"]+)"/;
const ITEM_RE = /<tr data-msg-id="(\d+)"[^>]*>([\s\S]*?)<\/tr>/gi;
const SUBJECT_RE = /<td class="subject">([\s\S]*?)<\/td>/i;
const TIME_RE = /<td class="time">([\s\S]*?)<\/td>/i;
const SENDER_RE = /<td class="sender">([\s\S]*?)<\/td>/i;
const TAG_RE = /<[^>]*>/g;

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

/** 去除 HTML 标签与常见实体，用于列表摘要字段 */
function stripTags(raw: string): string {
  const text = (raw || "").replace(TAG_RE, "");
  return text
    .replace(/&amp;/g, "&")
    .replace(/&nbsp;/g, " ")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&#039;/g, "'")
    .trim();
}

function pageHeaders(referer: string): Record<string, string> {
  return {
    Accept: "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language": "en-US,en;q=0.9",
    "User-Agent":
      "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36",
    ...(referer ? { Referer: referer } : {}),
  };
}

/** 带会话拉取 /en/inbox 原始 HTML */
async function fetchInbox(cookie: string): Promise<string> {
  const response = await fetchWithTimeout(`${BASE_URL}/en/inbox`, {
    method: "GET",
    headers: { ...pageHeaders(`${BASE_URL}/en`), Cookie: cookie },
  });
  if (!response.ok) throw new Error(`mohmal inbox: ${response.status}`);
  return response.text();
}

export async function generateEmail(
  channel: Channel = CHANNEL,
): Promise<InternalEmailInfo> {
  /* 1. 首页建立初始会话 */
  const home = await fetchWithTimeout(`${BASE_URL}/en`, {
    method: "GET",
    headers: pageHeaders(""),
  });
  if (!home.ok) throw new Error(`mohmal generate: ${home.status}`);
  let cookie = mergeCookieHeader("", home.headers);

  /* 2. 不跟随 302，从响应头收集 connect.sid */
  const create = await fetchWithTimeout(`${BASE_URL}/en/create/random`, {
    method: "POST",
    headers: {
      ...pageHeaders(`${BASE_URL}/en`),
      ...(cookie ? { Cookie: cookie } : {}),
    },
    redirect: "manual",
  });
  cookie = mergeCookieHeader(cookie, create.headers);
  if (!cookie) throw new Error("mohmal: 未获取到会话 Cookie");

  /* 3. 收件箱页解析邮箱地址 */
  const html = await fetchInbox(cookie);
  const address = ADDRESS_RE.exec(html)?.[1] || "";
  if (!address) throw new Error("mohmal: 收件箱页未返回邮箱地址");
  return { channel, email: address, token: cookie };
}

export async function getEmails(
  email: string,
  token: string,
): Promise<Email[]> {
  const cookie = (token || "").trim();
  if (!cookie) throw new Error("mohmal: token 为空（缺少会话）");

  const html = await fetchInbox(cookie);
  const emails: Email[] = [];
  for (const match of html.matchAll(ITEM_RE)) {
    const id = match[1];
    const row = match[2];
    const subject = SUBJECT_RE.exec(row)?.[1] || "";
    const date = TIME_RE.exec(row)?.[1] || "";
    const sender = SENDER_RE.exec(row)?.[1] || "";

    let bodyHtml = "";
    try {
      const detail = await fetchWithTimeout(`${BASE_URL}/en/message/${id}`, {
        method: "GET",
        headers: {
          ...pageHeaders(`${BASE_URL}/en/inbox`),
          Cookie: cookie,
        },
      });
      if (detail.ok) bodyHtml = await detail.text();
    } catch {
      /* 单封详情失败不影响其余邮件 */
    }

    emails.push(
      normalizeEmail(
        {
          id,
          from: stripTags(sender),
          to: email,
          subject: stripTags(subject),
          html: bodyHtml,
          date: stripTags(date),
        },
        email,
      ),
    );
  }
  return emails;
}

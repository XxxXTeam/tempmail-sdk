/*
 * Livewire2 共享引擎 — txen.de 与 burnermailbox.com 共用的 Laravel Livewire 组件协议。
 *
 * 平台流程：
 *   1. GET base      → 组件1（x-data 含 "in_app: true"）的 wire:initial-data
 *                      提供 fingerprint + serverMemo（含 domains）+ CSRF（hidden input）。
 *   2. POST actions  syncInput user + callMethod setDomain。
 *   3. POST actions  callMethod create 建箱。
 *   4. GET mailbox   → 组件2（x-data 含 "id: 0"）的 wire:initial-data。
 *   5. POST actions  fireEvent syncEmail [email]。
 *   6. POST app      fireEvent syncEmail + fetchMessages → 初始 messages，
 *                      合并响应 serverMemo 后作为后续轮询凭据。
 * 收信：POST app fireEvent fetchMessages → serverMemo.data.messages，
 *       每项 {id,date,subject,sender_email,content}，content 即完整 HTML 正文。
 *
 * 协议坑：
 *   - wire:initial-data 是 HTML 属性内的 JSON，属性值中的引号转义为 &quot;，
 *     必须先 HTML 反转义再解析。
 *   - 服务端对 fingerprint/serverMemo 的 JSON 键序敏感（键序变化触发 500），
 *     JS 的 JSON.parse/stringify 天然保序，无需特殊处理。
 *   - 每次 POST 必须带 x-csrf-token 与 x-livewire: true 头。
 *   - 组件1 的 memo 在步骤 2/3 间需用响应的 data/checksum/htmlHash 滚动合并。
 *   - 全程使用浏览器 UA。
 */

import { Email, Channel, InternalEmailInfo } from "../types";
import { normalizeEmail } from "../normalize";
import { fetchWithTimeout } from "../retry";

export const LIVEWIRE2_UA =
  "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36";

export interface Livewire2Site {
  label: string;
  base: string;
  actions: string;
  app: string;
  mailbox: string;
}

interface Livewire2Session {
  site: Livewire2Site;
  csrf: string;
  fingerprint: any;
  serverMemo: any;
  email: string;
  /** 会话 cookie（XSRF-TOKEN/_session 等），419 校验必需，按邮箱隔离存储 */
  cookies: Record<string, string>;
}

const INITIAL_DATA_RE = /wire:initial-data="([^"]*)"/;
const INPUT_TAG_RE = /<input[^>]*>/g;
const HIDDEN_RE = /type=(?:"hidden"|'hidden')/;
const VALUE_RE = /value="([^"]*)"/;

/** 从 Set-Cookie 响应头提取 cookie 行（Node 下 Headers 可能有 getSetCookie） */
function setCookieLines(headers: Headers): string[] {
  const h = headers as Headers & { getSetCookie?: () => string[] };
  if (typeof h.getSetCookie === "function") {
    return h.getSetCookie();
  }
  const one = headers.get("set-cookie");
  return one ? [one] : [];
}

/** 将响应 Set-Cookie 合并进 cookie 罐（只取 name=value，忽略属性） */
function jarUpdate(jar: Record<string, string>, headers: Headers): void {
  for (const line of setCookieLines(headers)) {
    const first = line.split(";")[0] ?? "";
    const eq = first.indexOf("=");
    if (eq <= 0) continue;
    jar[first.slice(0, eq).trim()] = first.slice(eq + 1).trim();
  }
}

/** cookie 罐转 Cookie 请求头值 */
function jarHeader(jar: Record<string, string>): string {
  return Object.entries(jar)
    .map(([k, v]) => `${k}=${v}`)
    .join("; ");
}

function decodeEntities(raw: string): string {
  return raw
    .replace(/&quot;/g, '"')
    .replace(/&#039;/g, "'")
    .replace(/&#39;/g, "'")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&amp;/g, "&");
}

/** 提取首个 hidden input 的 value 作为 CSRF token */
function findCSRF(page: string): string {
  const tags = page.match(INPUT_TAG_RE) || [];
  for (const tag of tags) {
    if (HIDDEN_RE.test(tag)) {
      const m = VALUE_RE.exec(tag);
      if (m) return decodeEntities(m[1]);
    }
  }
  throw new Error("livewire2: 页面缺少 CSRF token");
}

/** 按 x-data 标记提取组件 wire:initial-data（div 或 main 开标签均可承载）。
 * 属性顺序不固定（x-data 可能在 wire:initial-data 之后），故扫描整个开标签，
 * 引号感知地找到开标签结束的 >。 */
function findComponent(page: string, marker: string): any {
  let i = 0;
  while (i < page.length) {
    const lt = page.indexOf("<", i);
    if (lt < 0) break;
    const pos = lt;
    const rest = page.slice(pos);
    const boundary = " \t\n\r>";
    const isDiv = rest.startsWith("<div") && rest.length > 4 && boundary.includes(rest[4]);
    const isMain = rest.startsWith("<main") && rest.length > 5 && boundary.includes(rest[5]);
    if (!isDiv && !isMain) {
      i = pos + 1;
      continue;
    }
    /* 引号感知地找到开标签结束的 > */
    let end = -1;
    let quote = "";
    for (let j = pos + 1; j < page.length; j++) {
      const c = page[j];
      if (quote) {
        if (c === quote) quote = "";
        continue;
      }
      if (c === '"' || c === "'") {
        quote = c;
        continue;
      }
      if (c === ">") {
        end = j;
        break;
      }
    }
    if (end < 0) break;
    const tag = page.slice(pos, end + 1);
    i = end + 1;
    if (tag.includes("wire:initial-data") && tag.includes("x-data") && tag.includes(marker)) {
      const m = INITIAL_DATA_RE.exec(tag);
      if (m) return JSON.parse(decodeEntities(m[1]));
    }
  }
  throw new Error(`livewire2: 页面缺少 x-data 含 "${marker}" 的组件`);
}

async function getPage(
  url: string,
  referer: string | undefined,
  jar: Record<string, string>,
): Promise<string> {
  const headers: Record<string, string> = {
    Accept: "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "User-Agent": LIVEWIRE2_UA,
  };
  if (referer) headers["Referer"] = referer;
  const cookie = jarHeader(jar);
  if (cookie) headers["Cookie"] = cookie;
  const resp = await fetchWithTimeout(url, { headers }, 30000);
  if (!resp.ok) throw new Error(`livewire2: GET ${url} HTTP ${resp.status}`);
  jarUpdate(jar, resp.headers);
  return await resp.text();
}

async function post(
  site: Livewire2Site,
  url: string,
  payload: any,
  csrf: string,
  jar: Record<string, string>,
): Promise<any> {
  const headers: Record<string, string> = {
    "Content-Type": "application/json",
    Accept: "text/html, application/json",
    "User-Agent": LIVEWIRE2_UA,
    "X-CSRF-TOKEN": csrf,
    "X-Livewire": "true",
  };
  const cookie = jarHeader(jar);
  if (cookie) headers["Cookie"] = cookie;
  const resp = await fetchWithTimeout(
    url,
    {
      method: "POST",
      headers,
      body: JSON.stringify(payload),
    },
    30000,
  );
  jarUpdate(jar, resp.headers);
  const raw = await resp.text();
  if (!resp.ok) {
    throw new Error(`livewire2(${site.label}): HTTP ${resp.status}: ${raw.slice(0, 120)}`);
  }
  return JSON.parse(raw);
}

/** 用响应 serverMemo 滚动合并 data/htmlHash/checksum（保序更新既有键） */
function mergeMemo(memo: any, resp: any): void {
  const rm = resp.serverMemo || {};
  const rd = rm.data;
  if (rd && typeof rd === "object") {
    const md = memo.data && typeof memo.data === "object" ? memo.data : {};
    Object.assign(md, rd);
    memo.data = md;
  }
  for (const key of ["checksum", "htmlHash"]) {
    if (key in rm) memo[key] = rm[key];
  }
}

function randID(): string {
  const chars = "abcdefghijklmnopqrstuvwxyz0123456789";
  let s = "";
  for (let i = 0; i < 4; i++) s += chars[Math.floor(Math.random() * chars.length)];
  return s;
}

function randLocal(): string {
  const chars = "abcdefghijklmnopqrstuvwxyz0123456789";
  const n = 6 + Math.floor(Math.random() * 10);
  let s = "";
  for (let i = 0; i < n; i++) s += chars[Math.floor(Math.random() * chars.length)];
  return s;
}

function syncInput(value: string): any {
  return {
    type: "syncInput",
    payload: { id: randID(), name: "user", value },
  };
}

function callMethod(method: string, params: any[] = []): any {
  return { type: "callMethod", payload: { id: randID(), method, params } };
}

function fireEvent(event: string, params: any[] = []): any {
  return { type: "fireEvent", payload: { id: randID(), event, params } };
}

/** 通用建箱流程，返回 {email, tokenJson} */
export async function generateEmail(
  site: Livewire2Site,
  domain = "",
): Promise<{ email: string; tokenJson: string }> {
  /* CDN 间歇性下发缺 user/domain 字段的残缺首页 memo（后续 POST 必 500），
   * 检测到时重取首页，最多 3 次 */
  let jar: Record<string, string>;
  let csrf: string;
  let comp1: any;
  for (let attempt = 0; attempt < 3; attempt++) {
    jar = {};
    const page = await getPage(site.base, undefined, jar);
    csrf = findCSRF(page);
    comp1 = findComponent(page, "in_app: true");
    const data = comp1.serverMemo?.data || {};
    if ("user" in data && "domain" in data && "domains" in data && "email" in data) {
      return generateWithPage(site, csrf, comp1, jar, domain);
    }
  }
  throw new Error(`livewire2(${site.label}): 首页组件残缺（连续 3 次）`);
}

async function generateWithPage(
  site: Livewire2Site,
  csrf: string,
  comp1: any,
  jar: Record<string, string>,
  domain: string,
): Promise<{ email: string; tokenJson: string }> {
  const fingerprint = comp1.fingerprint;
  const memo1 = comp1.serverMemo;

  /* 域名选择 */
  if (!domain) {
    const domains = memo1?.data?.domains || [];
    if (domains.length > 0) domain = String(domains[0]);
  }
  if (!domain) throw new Error(`livewire2(${site.label}): 无可用域名`);

  const local = randLocal();

  /* 步骤2：syncInput user + setDomain */
  const payload: any = {
    fingerprint,
    serverMemo: memo1,
    updates: [syncInput(local), callMethod("setDomain", [domain])],
  };
  const resp1 = await post(site, site.actions, payload, csrf, jar);
  mergeMemo(memo1, resp1);

  /* 步骤3：create */
  payload.updates = [callMethod("create")];
  const resp2 = await post(site, site.actions, payload, csrf, jar);
  /* 站点每日限额等错误通过 effects.dispatches 报告 */
  const dispatches = resp2.effects?.dispatches || [];
  if (dispatches.length > 0) {
    const d = dispatches[0].data || {};
    if (d.type === "error") {
      throw new Error(`livewire2(${site.label}): 创建失败: ${d.message || "未知错误"}`);
    }
  }
  mergeMemo(memo1, resp2);

  const email = `${local}@${domain}`;

  /* 步骤4：mailbox 页组件2 */
  const mailboxPage = await getPage(site.mailbox, site.base, jar);
  const comp2 = findComponent(mailboxPage, "id: 0");
  const fingerprint2 = comp2.fingerprint;
  const memo2 = comp2.serverMemo;

  /* 步骤5：syncEmail */
  const payload2: any = {
    fingerprint: fingerprint2,
    serverMemo: memo2,
    updates: [fireEvent("syncEmail", [email])],
  };
  await post(site, site.actions, payload2, csrf, jar);

  /* 步骤6：syncEmail + fetchMessages（app 组件） */
  payload2.updates = [fireEvent("syncEmail", [email]), fireEvent("fetchMessages")];
  const resp5 = await post(site, site.app, payload2, csrf, jar);
  const sd = resp5.serverMemo?.data || {};
  if ("error" in sd) {
    throw new Error(`livewire2(${site.label}): 同步失败: ${sd.error}`);
  }

  const session: Livewire2Session = {
    site,
    csrf,
    fingerprint: fingerprint2,
    serverMemo: memo2,
    email,
    cookies: jar,
  };
  return { email, tokenJson: JSON.stringify(session) };
}

/** 通用收信（fetchMessages 轮询，content 即 HTML 正文） */
export async function getEmails(
  tokenJson: string,
  email: string,
  channel: Channel,
): Promise<Email[]> {
  const address = (email || "").trim();
  if (!address) throw new Error("livewire2: 非法邮箱地址");
  if (!(tokenJson || "").trim()) throw new Error("livewire2: token 缺失");

  const sess = JSON.parse(tokenJson) as Livewire2Session;
  const payload = {
    fingerprint: sess.fingerprint,
    serverMemo: sess.serverMemo,
    updates: [fireEvent("fetchMessages")],
  };
  const resp = await post(sess.site, sess.site.app, payload, sess.csrf, sess.cookies || {});
  const sd = resp.serverMemo?.data || {};
  if ("error" in sd) return [];

  const rows = sd.messages || [];
  return rows.map((row: any) =>
    normalizeEmail(
      {
        id: String(row.id || ""),
        from: String(row.sender_email || ""),
        to: address,
        subject: String(row.subject || ""),
        html: String(row.content || ""),
      },
      address,
    ),
  );
}

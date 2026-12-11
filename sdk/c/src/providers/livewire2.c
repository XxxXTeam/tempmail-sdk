/**
 * Livewire2 引擎 — txen.de 与 burnermailbox.com 共用的 Laravel Livewire 协议
 *
 * 建箱流程（严格按序）：
 *   1. GET base → 组件1（x-data 含 in_app: true）的 wire:initial-data 提供
 *      fingerprint + serverMemo（data.domains 为域名数组）；hidden input 为 CSRF。
 *   2. POST actions：syncInput user + callMethod setDomain，响应 serverMemo
 *      的 data/checksum/htmlHash 滚动合并进请求 memo。
 *   3. POST actions：callMethod create 建箱；effects.dispatches[0].data.type
 *      为 error 表示失败（如每日限额）。
 *   4. GET mailbox → 组件2（x-data 含 in_app: false）的 fingerprint/serverMemo。
 *   5. POST actions：fireEvent syncEmail [email]。
 *   6. POST app：fireEvent syncEmail + fetchMessages → 初始 messages，
 *      合并响应 serverMemo 后连同 fingerprint 存入 token。
 * 收信：POST app fireEvent fetchMessages → serverMemo.data.messages[]，
 * 每项 {id,date,subject,sender_email,content}，content 即完整 HTML 正文；
 * serverMemo.data 含 error 键视为失败返回空列表。
 *
 * 协议坑：
 *   - wire:initial-data 是 HTML 属性内的 JSON，属性值中的引号转义为 &quot;，
 *     必须先 HTML 反转义再解析。
 *   - 每次 POST 必须带 x-csrf-token 与 x-livewire: true 头，全程浏览器 UA。
 */
#include "tempmail_internal.h"
#include <time.h>

#define LW2_UA                                                                 \
  "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, "      \
  "like Gecko) Chrome/136.0.0.0 Safari/537.36"

/** 站点 URL 集与错误日志标签 */
typedef struct {
  const char *label;
  const char *base;
  const char *actions;
  const char *app;
  const char *mailbox;
} lw2_site_t;

static const lw2_site_t lw2_txen = {
    "txen-de",
    "https://txen.de",
    "https://txen.de/livewire/message/frontend.actions",
    "https://txen.de/livewire/message/frontend.app",
    "https://txen.de/mailbox/",
};

static const lw2_site_t lw2_burnermailbox = {
    "burnermailbox",
    "https://burnermailbox.com",
    "https://burnermailbox.com/livewire/message/frontend.actions",
    "https://burnermailbox.com/livewire/message/frontend.app",
    "https://burnermailbox.com/mailbox/",
};

/** 定长区间内查找子串（不依赖 memmem，兼容 MSVC） */
static const char *lw2_memfind(const char *hay, size_t haylen,
                               const char *needle) {
  size_t nlen = strlen(needle);
  if (!hay || nlen == 0 || haylen < nlen)
    return NULL;
  for (size_t i = 0; i + nlen <= haylen; i++) {
    if (memcmp(hay + i, needle, nlen) == 0)
      return hay + i;
  }
  return NULL;
}

/** HTML 属性值反转义（&quot; &amp; &lt; &gt; &#39; &#039; &nbsp;） */
static char *lw2_unescape(const char *s, size_t len) {
  char *out = (char *)malloc(len + 1);
  if (!out)
    return NULL;
  size_t o = 0;
  for (size_t i = 0; i < len;) {
    if (s[i] == '&' && len - i >= 4) {
      if (len - i >= 6 && strncmp(s + i, "&quot;", 6) == 0) {
        out[o++] = '"';
        i += 6;
        continue;
      }
      if (len - i >= 6 && strncmp(s + i, "&nbsp;", 6) == 0) {
        out[o++] = ' ';
        i += 6;
        continue;
      }
      if (len - i >= 5 && strncmp(s + i, "&amp;", 5) == 0) {
        out[o++] = '&';
        i += 5;
        continue;
      }
      if (len - i >= 4 && strncmp(s + i, "&lt;", 4) == 0) {
        out[o++] = '<';
        i += 4;
        continue;
      }
      if (len - i >= 4 && strncmp(s + i, "&gt;", 4) == 0) {
        out[o++] = '>';
        i += 4;
        continue;
      }
      if (len - i >= 5 && strncmp(s + i, "&#39;", 5) == 0) {
        out[o++] = '\'';
        i += 5;
        continue;
      }
      if (len - i >= 6 && strncmp(s + i, "&#039;", 6) == 0) {
        out[o++] = '\'';
        i += 6;
        continue;
      }
    }
    out[o++] = s[i++];
  }
  out[o] = '\0';
  return out;
}

/** 提取首个 hidden input 的 value 作为 CSRF token */
static char *lw2_find_csrf(const char *page) {
  const char *p = page;
  while ((p = strstr(p, "<input")) != NULL) {
    const char *tag_end = strchr(p, '>');
    if (!tag_end)
      break;
    size_t tag_len = (size_t)(tag_end - p);
    int hidden = lw2_memfind(p, tag_len, "type=\"hidden\"") != NULL ||
                 lw2_memfind(p, tag_len, "type='hidden'") != NULL;
    if (hidden) {
      const char *v = strstr(p, "value=\"");
      if (v && v < tag_end) {
        const char *vs = v + strlen("value=\"");
        const char *ve = strchr(vs, '"');
        if (ve)
          return lw2_unescape(vs, (size_t)(ve - vs));
      }
    }
    p = tag_end + 1;
  }
  return NULL;
}

/**
 * 按 x-data 标记提取组件 wire:initial-data（div 或 main）。
 * 属性顺序不固定（x-data 可能在 wire:initial-data 之后），故扫描完整开标签：
 * 引号感知地找到标签结束的 '>'（属性值内的 '>' 不截断），
 * 要求整个标签含 wire:initial-data、x-data 与 marker。
 * 返回反转义后的 JSON 字符串（需 free）。
 */
static char *lw2_find_component(const char *page, const char *marker) {
  static const char *attr = "wire:initial-data=\"";
  size_t alen = strlen(attr);
  const char *p = page;
  while (*p) {
    const char *lt = strchr(p, '<');
    if (!lt)
      break;
    int is_div = strncmp(lt, "<div", 4) == 0 && lt[4] &&
                 (lt[4] == ' ' || lt[4] == '>' || lt[4] == '\t' ||
                  lt[4] == '\n' || lt[4] == '\r');
    int is_main = strncmp(lt, "<main", 5) == 0 && lt[5] &&
                  (lt[5] == ' ' || lt[5] == '>' || lt[5] == '\t' ||
                   lt[5] == '\n' || lt[5] == '\r');
    if (!is_div && !is_main) {
      p = lt + 1;
      continue;
    }
    const char *end = NULL;
    char quote = 0;
    for (const char *j = lt + 1; *j; j++) {
      char c = *j;
      if (quote) {
        if (c == quote)
          quote = 0;
        continue;
      }
      if (c == '"' || c == '\'') {
        quote = c;
        continue;
      }
      if (c == '>') {
        end = j;
        break;
      }
    }
    if (!end)
      break;
    size_t tag_len = (size_t)(end + 1 - lt);
    if (lw2_memfind(lt, tag_len, "wire:initial-data") &&
        lw2_memfind(lt, tag_len, "x-data") &&
        lw2_memfind(lt, tag_len, marker)) {
      const char *v = lw2_memfind(lt, tag_len, attr);
      if (v) {
        const char *vs = v + alen;
        const char *ve = strchr(vs, '"');
        if (ve && ve < end)
          return lw2_unescape(vs, (size_t)(ve - vs));
      }
    }
    p = end + 1;
  }
  return NULL;
}

#define LW2_MAX_COOKIES 8

/** 会话 Cookie 表项（XSRF-TOKEN / _session 等；Laravel 加密 cookie 可达 1KB+） */
typedef struct {
  char k[64];
  char v[2048];
} lw2_cookie_t;

/**
 * 合并两段 Cookie 串（"a=1; b=2"），同名后者覆盖前者。
 * tm_http_request 无全局 Cookie 罐，livewire2 全程手动维护会话。
 * 返回合并后的 Cookie 串（需 free）；无有效项返回空串。
 */
static char *lw2_cookie_merge(const char *a, const char *b) {
  lw2_cookie_t tab[LW2_MAX_COOKIES];
  int n = 0;
  const char *src[2] = {a, b};
  for (int s = 0; s < 2; s++) {
    const char *p = src[s];
    while (p && *p && n < LW2_MAX_COOKIES) {
      const char *semi = strstr(p, "; ");
      size_t len = semi ? (size_t)(semi - p) : strlen(p);
      const char *eq = (const char *)memchr(p, '=', len);
      if (eq) {
        size_t klen = (size_t)(eq - p);
        size_t vlen = len - klen - 1;
        if (klen > 0 && klen < sizeof(tab[0].k) && vlen < sizeof(tab[0].v)) {
          int idx = -1;
          for (int i = 0; i < n; i++) {
            if (strlen(tab[i].k) == klen && strncmp(tab[i].k, p, klen) == 0) {
              idx = i;
              break;
            }
          }
          if (idx < 0)
            idx = n++;
          memcpy(tab[idx].k, p, klen);
          tab[idx].k[klen] = '\0';
          memcpy(tab[idx].v, eq + 1, vlen);
          tab[idx].v[vlen] = '\0';
        }
      }
      if (!semi)
        break;
      p = semi + 2;
    }
  }
  if (n == 0)
    return tm_strdup("");
  size_t total = 1;
  for (int i = 0; i < n; i++)
    total += strlen(tab[i].k) + strlen(tab[i].v) + 2;
  char *out = (char *)malloc(total);
  if (!out)
    return NULL;
  size_t o = 0;
  for (int i = 0; i < n; i++) {
    if (i > 0) {
      out[o++] = ';';
      out[o++] = ' ';
    }
    o += (size_t)snprintf(out + o, total - o, "%s=%s", tab[i].k, tab[i].v);
  }
  return out;
}

/** 4 位随机小写字母数字 id（update payload 用） */
static void lw2_rand_id(char out[5]) {
  static const char chars[] = "abcdefghijklmnopqrstuvwxyz0123456789";
  for (int i = 0; i < 4; i++)
    out[i] = chars[rand() % (int)(sizeof(chars) - 1)];
  out[4] = '\0';
}
/** 6-15 位随机本地名 */
static void lw2_rand_local(char *out, size_t cap) {
  static const char chars[] = "abcdefghijklmnopqrstuvwxyz0123456789";
  int n = 6 + rand() % 10;
  if ((size_t)n >= cap)
    n = (int)cap - 1;
  for (int i = 0; i < n; i++)
    out[i] = chars[rand() % (int)(sizeof(chars) - 1)];
  out[n] = '\0';
}

/** GET 页面（可带 Referer 与会话 Cookie），返回响应体（需 free） */
static char *lw2_get_page(const char *url, const char *referer,
                          const char *cookie, char **cookie_io) {
  char *ref = NULL;
  if (referer && referer[0]) {
    size_t n = strlen(referer) + 16;
    ref = (char *)malloc(n);
    if (ref)
      snprintf(ref, n, "Referer: %s", referer);
  }
  char *ck = NULL;
  if (cookie && cookie[0]) {
    size_t n = strlen(cookie) + 16;
    ck = (char *)malloc(n);
    if (ck)
      snprintf(ck, n, "Cookie: %s", cookie);
  }
  const char *headers[5];
  int h = 0;
  headers[h++] = "Accept: text/html,application/xhtml+xml,application/xml;"
                 "q=0.9,*/*;q=0.8";
  headers[h++] = "User-Agent: " LW2_UA;
  if (ref)
    headers[h++] = ref;
  if (ck)
    headers[h++] = ck;
  headers[h] = NULL;
  tm_http_response_t *resp = tm_http_request(TM_HTTP_GET, url, headers, NULL, 20);
  free(ref);
  free(ck);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("livewire2: GET %s 失败 http %ld", url, resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  if (cookie_io) {
    char *merged = lw2_cookie_merge(*cookie_io, resp->cookies);
    if (merged) {
      free(*cookie_io);
      *cookie_io = merged;
    }
  }
  char *body = tm_strdup(resp->body ? resp->body : "");
  tm_http_response_free(resp);
  return body;
}

/** POST Livewire 端点，返回响应体（需 free）；非 2xx 返回 NULL */
static char *lw2_post(const char *label, const char *url, const char *body,
                      const char *csrf, const char *cookie,
                      char **cookie_io) {
  size_t n = strlen(csrf) + 24;
  char *csrf_line = (char *)malloc(n);
  if (!csrf_line)
    return NULL;
  snprintf(csrf_line, n, "X-CSRF-TOKEN: %s", csrf);
  char *ck = NULL;
  if (cookie && cookie[0]) {
    size_t cn = strlen(cookie) + 16;
    ck = (char *)malloc(cn);
    if (ck)
      snprintf(ck, cn, "Cookie: %s", cookie);
  }
  const char *headers[7];
  int h = 0;
  headers[h++] = "Content-Type: application/json";
  headers[h++] = "Accept: text/html, application/json";
  headers[h++] = "User-Agent: " LW2_UA;
  headers[h++] = "X-Livewire: true";
  headers[h++] = csrf_line;
  if (ck)
    headers[h++] = ck;
  headers[h] = NULL;
  tm_http_response_t *resp =
      tm_http_request(TM_HTTP_POST, url, headers, body, 20);
  free(csrf_line);
  free(ck);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("livewire2(%s): POST 失败 http %ld", label,
               resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  if (cookie_io) {
    char *merged = lw2_cookie_merge(*cookie_io, resp->cookies);
    if (merged) {
      free(*cookie_io);
      *cookie_io = merged;
    }
  }
  char *out = tm_strdup(resp->body ? resp->body : "");
  tm_http_response_free(resp);
  return out;
}

/** {"type":"syncInput","payload":{"id":<4位>,"name":"user","value":<local>}} */
static cJSON *lw2_upd_sync_input(const char *local) {
  char id[5];
  lw2_rand_id(id);
  cJSON *u = cJSON_CreateObject();
  cJSON *p = cJSON_CreateObject();
  cJSON_AddStringToObject(u, "type", "syncInput");
  cJSON_AddStringToObject(p, "id", id);
  cJSON_AddStringToObject(p, "name", "user");
  cJSON_AddStringToObject(p, "value", local);
  cJSON_AddItemToObject(u, "payload", p);
  return u;
}

/** {"type":"callMethod","payload":{"id":<4位>,"method":<m>,"params":[...]}} */
static cJSON *lw2_upd_call(const char *method, const char *param) {
  char id[5];
  lw2_rand_id(id);
  cJSON *u = cJSON_CreateObject();
  cJSON *p = cJSON_CreateObject();
  cJSON *params = cJSON_CreateArray();
  cJSON_AddStringToObject(u, "type", "callMethod");
  cJSON_AddStringToObject(p, "id", id);
  cJSON_AddStringToObject(p, "method", method);
  if (param)
    cJSON_AddItemToArray(params, cJSON_CreateString(param));
  cJSON_AddItemToObject(p, "params", params);
  cJSON_AddItemToObject(u, "payload", p);
  return u;
}

/** {"type":"fireEvent","payload":{"id":<4位>,"event":<e>,"params":[...]}} */
static cJSON *lw2_upd_event(const char *event, const char *param) {
  char id[5];
  lw2_rand_id(id);
  cJSON *u = cJSON_CreateObject();
  cJSON *p = cJSON_CreateObject();
  cJSON *params = cJSON_CreateArray();
  cJSON_AddStringToObject(u, "type", "fireEvent");
  cJSON_AddStringToObject(p, "id", id);
  cJSON_AddStringToObject(p, "event", event);
  if (param)
    cJSON_AddItemToArray(params, cJSON_CreateString(param));
  cJSON_AddItemToObject(p, "params", params);
  cJSON_AddItemToObject(u, "payload", p);
  return u;
}

/** updates 数组（1 或 2 项） */
static cJSON *lw2_updates1(cJSON *a) {
  cJSON *arr = cJSON_CreateArray();
  cJSON_AddItemToArray(arr, a);
  return arr;
}

static cJSON *lw2_updates2(cJSON *a, cJSON *b) {
  cJSON *arr = cJSON_CreateArray();
  cJSON_AddItemToArray(arr, a);
  cJSON_AddItemToArray(arr, b);
  return arr;
}

/** 组装 POST body：{fingerprint, serverMemo, updates}（updates 所有权转移） */
static char *lw2_payload(const cJSON *fp, const cJSON *memo, cJSON *updates) {
  cJSON *p = cJSON_CreateObject();
  if (!p) {
    cJSON_Delete(updates);
    return NULL;
  }
  cJSON *fpd = fp ? cJSON_Duplicate(fp, 1) : NULL;
  cJSON *md = memo ? cJSON_Duplicate(memo, 1) : NULL;
  cJSON_AddItemToObject(p, "fingerprint", fpd ? fpd : cJSON_CreateNull());
  cJSON_AddItemToObject(p, "serverMemo", md ? md : cJSON_CreateNull());
  cJSON_AddItemToObject(p, "updates", updates);
  char *s = cJSON_PrintUnformatted(p);
  cJSON_Delete(p);
  return s;
}

/** 对象内按 key 覆盖写入（先 detach 旧值再追加副本） */
/** 对象内按 key 原位替换（保持键序，服务器对 memo 键序敏感）；键不存在时追加 */
static void lw2_memo_set(cJSON *obj, const char *key, const cJSON *val) {
  cJSON *dup = val ? cJSON_Duplicate(val, 1) : NULL;
  cJSON *old = cJSON_GetObjectItemCaseSensitive(obj, key);
  if (old) {
    if (dup)
      cJSON_ReplaceItemViaPointer(obj, old, dup);
    return;
  }
  if (dup)
    cJSON_AddItemToObject(obj, key, dup);
}

/** 用响应 serverMemo 的 data/checksum/htmlHash 滚动合并请求 memo */
static void lw2_merge_memo(cJSON *memo, const cJSON *resp) {
  const cJSON *rm = cJSON_GetObjectItemCaseSensitive(resp, "serverMemo");
  if (!cJSON_IsObject(rm))
    return;
  cJSON *md = cJSON_GetObjectItemCaseSensitive(memo, "data");
  if (!cJSON_IsObject(md))
    return;
  const cJSON *rd = cJSON_GetObjectItemCaseSensitive(rm, "data");
  if (cJSON_IsObject(rd)) {
    for (const cJSON *c = rd->child; c; c = c->next) {
      if (c->string)
        lw2_memo_set(md, c->string, c);
    }
  }
  const cJSON *ck = cJSON_GetObjectItemCaseSensitive(rm, "checksum");
  if (ck)
    lw2_memo_set(memo, "checksum", ck);
  const cJSON *hh = cJSON_GetObjectItemCaseSensitive(rm, "htmlHash");
  if (hh)
    lw2_memo_set(memo, "htmlHash", hh);
}

/** JSON 标量转字符串（消息 id 可能为字符串或数字） */
static char *lw2_scalar_str(const cJSON *item) {
  if (!item)
    return tm_strdup("");
  if (cJSON_IsString(item) && item->valuestring)
    return tm_strdup(item->valuestring);
  if (cJSON_IsNumber(item)) {
    char buf[32];
    if (item->valuedouble == (double)(long long)item->valuedouble)
      snprintf(buf, sizeof(buf), "%lld", (long long)item->valuedouble);
    else
      snprintf(buf, sizeof(buf), "%g", item->valuedouble);
    return tm_strdup(buf);
  }
  return tm_strdup("");
}

/** 通用建箱流程（严格 6 步），channel 用于渠道归属 */
static tm_email_info_t *lw2_generate(const lw2_site_t *site,
                                     tm_channel_t channel) {
  srand((unsigned)time(NULL));

  /* 步骤1：首页组件1 + CSRF；cookie 贯穿全程（Laravel CSRF 校验绑定会话）。
     站点/CDN 会间歇下发缺 user/domain 字段的旧渲染变体，其 checksum 与完整
     memo 不匹配会导致后续 POST 500，故残缺时重取首页（最多 3 次）。 */
  char *cookie = NULL;
  char *csrf = NULL;
  char *comp1_raw = NULL;
  for (int attempt = 0; attempt < 3 && !comp1_raw; attempt++) {
    char *page = lw2_get_page(site->base, NULL, cookie, &cookie);
    if (!page)
      continue;
    char *csrf_try = lw2_find_csrf(page);
    char *raw_try = lw2_find_component(page, "in_app: true");
    free(page);
    if (!csrf_try || !raw_try) {
      free(csrf_try);
      free(raw_try);
      continue;
    }
    cJSON *parsed = cJSON_Parse(raw_try);
    cJSON *data_try = cJSON_GetObjectItemCaseSensitive(
        cJSON_GetObjectItemCaseSensitive(parsed, "serverMemo"), "data");
    if (cJSON_IsObject(data_try) &&
        cJSON_GetObjectItemCaseSensitive(data_try, "user") &&
        cJSON_GetObjectItemCaseSensitive(data_try, "domain")) {
      csrf = csrf_try;
      comp1_raw = raw_try;
    } else {
      cJSON_Delete(parsed);
      free(csrf_try);
      free(raw_try);
    }
  }
  if (!csrf || !comp1_raw) {
    TM_LOG_ERR("livewire2(%s): 首页组件 memo 残缺（缺少 user/domain），重取未恢复",
               site->label);
    free(csrf);
    free(cookie);
    free(comp1_raw);
    return NULL;
  }
  cJSON *c1 = cJSON_Parse(comp1_raw);
  free(comp1_raw);
  if (!c1) {
    TM_LOG_ERR("livewire2(%s): 组件1解析失败", site->label);
    free(csrf);
    free(cookie);
    return NULL;
  }
  cJSON *fp1 = cJSON_GetObjectItemCaseSensitive(c1, "fingerprint");
  cJSON *memo1 = cJSON_GetObjectItemCaseSensitive(c1, "serverMemo");
  cJSON *data1 = cJSON_GetObjectItemCaseSensitive(memo1, "data");
  cJSON *domains = cJSON_GetObjectItemCaseSensitive(data1, "domains");
  const char *domain = "";
  if (cJSON_IsArray(domains) && cJSON_GetArraySize(domains) > 0) {
    cJSON *d0 = cJSON_GetArrayItem(domains, 0);
    if (cJSON_IsString(d0) && d0->valuestring)
      domain = d0->valuestring;
  }
  if (!fp1 || !cJSON_IsObject(memo1) || !domain[0]) {
    TM_LOG_ERR("livewire2(%s): 组件1缺少 fingerprint/serverMemo/域名",
               site->label);
    cJSON_Delete(c1);
    free(csrf);
    free(cookie);
    return NULL;
  }
  /* 域名指向组件1内部，先复制，步骤3后组件1即释放 */
  char domain_buf[128];
  snprintf(domain_buf, sizeof(domain_buf), "%s", domain);
  char local[32];
  lw2_rand_local(local, sizeof(local));

  /* 步骤2：syncInput user + setDomain，响应 memo 滚动合并 */
  char *body = lw2_payload(fp1, memo1,
                           lw2_updates2(lw2_upd_sync_input(local),
                                        lw2_upd_call("setDomain", domain_buf)));
  char *raw = body ? lw2_post(site->label, site->actions, body, csrf, cookie, &cookie) : NULL;
  free(body);
  if (!raw) {
    cJSON_Delete(c1);
    free(csrf);
    free(cookie);
    return NULL;
  }
  cJSON *r2 = cJSON_Parse(raw);
  free(raw);
  if (!r2) {
    TM_LOG_ERR("livewire2(%s): 步骤2响应解析失败", site->label);
    cJSON_Delete(c1);
    free(csrf);
    free(cookie);
    return NULL;
  }
  lw2_merge_memo(memo1, r2);
  cJSON_Delete(r2);

  /* 步骤3：create 建箱；effects.dispatches 的 error 为站点限额等失败 */
  body = lw2_payload(fp1, memo1, lw2_updates1(lw2_upd_call("create", NULL)));
  raw = body ? lw2_post(site->label, site->actions, body, csrf, cookie, &cookie) : NULL;
  free(body);
  if (!raw) {
    cJSON_Delete(c1);
    free(csrf);
    free(cookie);
    return NULL;
  }
  cJSON *r3 = cJSON_Parse(raw);
  free(raw);
  if (!r3) {
    TM_LOG_ERR("livewire2(%s): 步骤3响应解析失败", site->label);
    cJSON_Delete(c1);
    free(csrf);
    free(cookie);
    return NULL;
  }
  cJSON *dispatches =
      cJSON_GetObjectItemCaseSensitive(cJSON_GetObjectItemCaseSensitive(
                                           r3, "effects"),
                                       "dispatches");
  if (cJSON_IsArray(dispatches) && cJSON_GetArraySize(dispatches) > 0) {
    cJSON *dd = cJSON_GetObjectItemCaseSensitive(
        cJSON_GetArrayItem(dispatches, 0), "data");
    const char *dtype =
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(dd, "type"), "");
    if (strcmp(dtype, "error") == 0) {
      const char *msg =
          TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(dd, "message"), "");
      TM_LOG_ERR("livewire2(%s): 创建失败: %s", site->label, msg);
      cJSON_Delete(r3);
      cJSON_Delete(c1);
      free(csrf);
    free(cookie);
      free(cookie);
      return NULL;
    }
  }
  lw2_merge_memo(memo1, r3);
  cJSON_Delete(r3);
  cJSON_Delete(c1);

  /* 邮箱地址 = 随机本地名@选中域名 */
  size_t elen = strlen(local) + strlen(domain_buf) + 2;
  char *email = (char *)malloc(elen);
  if (!email) {
    free(csrf);
    free(cookie);
    return NULL;
  }
  snprintf(email, elen, "%s@%s", local, domain_buf);

  /* 步骤4：mailbox 页组件2（frontend.app，x-data 标记 id: 0；同 Go 实现） */
  char *mbox = lw2_get_page(site->mailbox, site->base, cookie, &cookie);
  char *comp2_raw = mbox ? lw2_find_component(mbox, "id: 0") : NULL;
  free(mbox);
  if (!comp2_raw) {
    TM_LOG_ERR("livewire2(%s): mailbox 页缺少组件2", site->label);
    free(email);
    free(csrf);
    free(cookie);
    return NULL;
  }
  cJSON *c2 = cJSON_Parse(comp2_raw);
  free(comp2_raw);
  if (!c2) {
    TM_LOG_ERR("livewire2(%s): 组件2解析失败", site->label);
    free(email);
    free(csrf);
    free(cookie);
    return NULL;
  }
  cJSON *fp2 = cJSON_GetObjectItemCaseSensitive(c2, "fingerprint");
  cJSON *memo2 = cJSON_GetObjectItemCaseSensitive(c2, "serverMemo");
  if (!fp2 || !cJSON_IsObject(memo2)) {
    TM_LOG_ERR("livewire2(%s): 组件2缺少 fingerprint/serverMemo", site->label);
    cJSON_Delete(c2);
    free(email);
    free(csrf);
    free(cookie);
    return NULL;
  }

  /* 步骤5：mailbox 组件同步地址 */
  body = lw2_payload(fp2, memo2,
                     lw2_updates1(lw2_upd_event("syncEmail", email)));
  raw = body ? lw2_post(site->label, site->actions, body, csrf, cookie, &cookie) : NULL;
  free(body);
  if (!raw) {
    cJSON_Delete(c2);
    free(email);
    free(csrf);
    free(cookie);
    return NULL;
  }
  free(raw);

  /* 步骤6：syncEmail + fetchMessages → 初始 messages，合并 memo2 入 token */
  body = lw2_payload(
      fp2, memo2,
      lw2_updates2(lw2_upd_event("syncEmail", email),
                   lw2_upd_event("fetchMessages", NULL)));
  raw = body ? lw2_post(site->label, site->app, body, csrf, cookie, &cookie) : NULL;
  free(body);
  if (!raw) {
    cJSON_Delete(c2);
    free(email);
    free(csrf);
    free(cookie);
    return NULL;
  }
  cJSON *r6 = cJSON_Parse(raw);
  free(raw);
  if (!r6) {
    TM_LOG_ERR("livewire2(%s): 步骤6响应解析失败", site->label);
    cJSON_Delete(c2);
    free(email);
    free(csrf);
    free(cookie);
    return NULL;
  }
  cJSON *sd6 = cJSON_GetObjectItemCaseSensitive(
      cJSON_GetObjectItemCaseSensitive(r6, "serverMemo"), "data");
  const char *err6 =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(sd6, "error"), "");
  if (err6[0]) {
    TM_LOG_ERR("livewire2(%s): 同步失败: %s", site->label, err6);
    cJSON_Delete(r6);
    cJSON_Delete(c2);
    free(email);
    free(csrf);
    free(cookie);
    return NULL;
  }
  lw2_merge_memo(memo2, r6);
  cJSON_Delete(r6);

  /* 会话凭据：fingerprint + 合并后的 serverMemo + csrf + Cookie + 端点 URL */
  cJSON *tok = cJSON_CreateObject();
  cJSON_AddStringToObject(tok, "label", site->label);
  cJSON_AddStringToObject(tok, "csrf", csrf);
  cJSON_AddStringToObject(tok, "cookie", cookie ? cookie : "");
  cJSON_AddStringToObject(tok, "actionsUrl", site->actions);
  cJSON_AddStringToObject(tok, "appUrl", site->app);
  cJSON_AddStringToObject(tok, "email", email);
  cJSON_AddItemToObject(tok, "fingerprint", cJSON_Duplicate(fp2, 1));
  cJSON_AddItemToObject(tok, "serverMemo", cJSON_Duplicate(memo2, 1));
  char *token = cJSON_PrintUnformatted(tok);
  cJSON_Delete(tok);
  cJSON_Delete(c2);
  free(csrf);
  free(cookie);
  if (!token) {
    free(email);
    return NULL;
  }

  tm_email_info_t *info = tm_email_info_new();
  if (!info) {
    free(email);
    free(token);
    return NULL;
  }
  info->channel = channel;
  info->email = email;
  info->token = token;
  return info;
}

/** 通用收信：fetchMessages 轮询，content 即完整 HTML 正文 */
static tm_email_t *lw2_get_emails(const char *email, const char *token,
                                  int *count) {
  *count = 0;
  if (!email || !email[0]) {
    TM_LOG_ERR("livewire2: 邮箱地址为空");
    return NULL;
  }
  if (!token || !token[0]) {
    TM_LOG_ERR("livewire2: token 缺失");
    return NULL;
  }
  cJSON *sess = cJSON_Parse(token);
  if (!sess) {
    TM_LOG_ERR("livewire2: token 解析失败");
    return NULL;
  }
  const char *csrf =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(sess, "csrf"), "");
  const char *app =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(sess, "appUrl"), "");
  cJSON *fp = cJSON_GetObjectItemCaseSensitive(sess, "fingerprint");
  cJSON *memo = cJSON_GetObjectItemCaseSensitive(sess, "serverMemo");
  if (!csrf[0] || !app[0] || !fp || !cJSON_IsObject(memo)) {
    TM_LOG_ERR("livewire2: token 缺少会话字段");
    cJSON_Delete(sess);
    return NULL;
  }
  /* label 指向 sess 内部，sess 释放后日志仍需使用 */
  char label_buf[32];
  snprintf(label_buf, sizeof(label_buf), "%s",
           TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(sess, "label"),
                       "livewire2"));
  char *cookie =
      tm_strdup(TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(sess, "cookie"),
                            ""));

  char *body = lw2_payload(fp, memo,
                           lw2_updates1(lw2_upd_event("fetchMessages", NULL)));
  /* csrf/app/cookie 指向 sess 内部，POST 完成后才能释放 */
  char *raw = body ? lw2_post(label_buf, app, body, csrf, cookie, NULL) : NULL;
  free(body);
  free(cookie);
  cJSON_Delete(sess);
  if (!raw)
    return NULL;
  cJSON *resp = cJSON_Parse(raw);
  free(raw);
  if (!resp)
    return NULL;

  cJSON *sd = cJSON_GetObjectItemCaseSensitive(
      cJSON_GetObjectItemCaseSensitive(resp, "serverMemo"), "data");
  if (!cJSON_IsObject(sd)) {
    cJSON_Delete(resp);
    return NULL;
  }
  if (cJSON_GetObjectItemCaseSensitive(sd, "error")) {
    TM_LOG_ERR("livewire2(%s): 收信返回 error", label_buf);
    cJSON_Delete(resp);
    return NULL; /* 视为失败返回空列表 */
  }
  cJSON *rows = cJSON_GetObjectItemCaseSensitive(sd, "messages");
  int n = cJSON_IsArray(rows) ? cJSON_GetArraySize(rows) : 0;
  if (n <= 0) {
    cJSON_Delete(resp);
    return NULL;
  }

  tm_email_t *emails = tm_emails_new(n);
  if (!emails) {
    *count = -1;
    cJSON_Delete(resp);
    return NULL;
  }

  int out = 0;
  for (int i = 0; i < n; i++) {
    cJSON *item = cJSON_GetArrayItem(rows, i);
    if (!cJSON_IsObject(item))
      continue;
    char *id = lw2_scalar_str(cJSON_GetObjectItemCaseSensitive(item, "id"));
    if (!id)
      continue;
    cJSON *flat = cJSON_CreateObject();
    cJSON_AddStringToObject(flat, "id", id);
    cJSON_AddStringToObject(
        flat, "from",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "sender_email"),
                    ""));
    cJSON_AddStringToObject(flat, "to", email);
    cJSON_AddStringToObject(
        flat, "subject",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "subject"), ""));
    cJSON_AddStringToObject(
        flat, "html",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "content"), ""));
    cJSON_AddStringToObject(
        flat, "date",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "date"), ""));
    emails[out++] = tm_normalize_email(flat, email);
    cJSON_Delete(flat);
    free(id);
  }

  cJSON_Delete(resp);
  if (out == 0) {
    free(emails);
    return NULL;
  }
  if (out < n) {
    tm_email_t *shrunk =
        (tm_email_t *)realloc(emails, sizeof(tm_email_t) * (size_t)out);
    if (shrunk)
      emails = shrunk;
  }
  *count = out;
  return emails;
}

/** txen.de 建箱 */
tm_email_info_t *tm_provider_txen_de_generate(void) {
  return lw2_generate(&lw2_txen, CHANNEL_TXEN_DE);
}

/** txen.de 收信 */
tm_email_t *tm_provider_txen_de_get_emails(const char *email,
                                           const char *token, int *count) {
  return lw2_get_emails(email, token, count);
}

/** burnermailbox 建箱 */
tm_email_info_t *tm_provider_burnermailbox_generate(void) {
  return lw2_generate(&lw2_burnermailbox, CHANNEL_BURNERMAILBOX);
}

/** burnermailbox 收信 */
tm_email_t *tm_provider_burnermailbox_get_emails(const char *email,
                                                 const char *token,
                                                 int *count) {
  return lw2_get_emails(email, token, count);
}

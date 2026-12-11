/**
 * Mohmal 渠道 — https://www.mohmal.com
 *
 * 会话型（connect.sid Cookie）：
 *   1. GET /en 首页建立初始会话。
 *   2. POST /en/create/random 随机分配地址，302 跳转 /en/inbox 并下发
 * connect.sid； 不跟随重定向以读取 302 响应头中的 Set-Cookie。
 *   3. GET /en/inbox 解析 <div class="email" data-email="xxx@yyy"> 与
 *      <tr data-msg-id="N"> 邮件摘要（subject/time/sender 三列）。
 *   4. GET /en/message/{id} 返回该封完整 HTML 正文。
 * 会话隔离：tm_http_request 无全局 Cookie 罐，读取时按请求显式携带 token 中的
 * Cookie。
 */
#include "tempmail_internal.h"

#define MH_BASE "https://www.mohmal.com"

#define MH_MAX_COOKIES 16

typedef struct {
  char k[64];
  char v[1024];
} mh_cookie_t;

/** 小写化（仅 ASCII，用于 HTML 标签的大小写无关匹配） */
static char mh_lower(char c) {
  return (c >= 'A' && c <= 'Z') ? (char)(c + 32) : c;
}

/** 在定长区间内做大小写无关查找 */
static const char *mh_memfind_ci(const char *hay, size_t haylen,
                                 const char *needle) {
  size_t nlen = strlen(needle);
  if (!hay || nlen == 0 || haylen < nlen)
    return NULL;
  for (size_t i = 0; i + nlen <= haylen; i++) {
    size_t j = 0;
    while (j < nlen && mh_lower(hay[i + j]) == mh_lower(needle[j]))
      j++;
    if (j == nlen)
      return hay + i;
  }
  return NULL;
}

/** 大小写无关查找（needle 需以 NUL 结尾） */
static const char *mh_find_ci(const char *hay, const char *needle) {
  return hay ? mh_memfind_ci(hay, strlen(hay), needle) : NULL;
}

/** 去除 HTML 标签、解码常见实体并去除首尾空白 */
static char *mh_strip_tags(const char *raw, size_t len) {
  char *tmp = (char *)malloc(len + 1);
  if (!tmp)
    return tm_strdup("");
  size_t o = 0;
  int in_tag = 0;
  for (size_t i = 0; i < len; i++) {
    char c = raw[i];
    if (c == '<') {
      in_tag = 1;
    } else if (c == '>') {
      in_tag = 0;
    } else if (!in_tag) {
      tmp[o++] = c;
    }
  }
  tmp[o] = '\0';

  char *out = (char *)malloc(o + 1);
  if (!out) {
    free(tmp);
    return tm_strdup("");
  }
  size_t w = 0;
  for (size_t i = 0; i < o;) {
    if (tmp[i] == '&') {
      if (strncmp(tmp + i, "&amp;", 5) == 0) {
        out[w++] = '&';
        i += 5;
        continue;
      }
      if (strncmp(tmp + i, "&nbsp;", 6) == 0) {
        out[w++] = ' ';
        i += 6;
        continue;
      }
      if (strncmp(tmp + i, "&lt;", 4) == 0) {
        out[w++] = '<';
        i += 4;
        continue;
      }
      if (strncmp(tmp + i, "&gt;", 4) == 0) {
        out[w++] = '>';
        i += 4;
        continue;
      }
      if (strncmp(tmp + i, "&quot;", 6) == 0) {
        out[w++] = '"';
        i += 6;
        continue;
      }
      if (strncmp(tmp + i, "&#39;", 5) == 0) {
        out[w++] = '\'';
        i += 5;
        continue;
      }
      if (strncmp(tmp + i, "&#039;", 6) == 0) {
        out[w++] = '\'';
        i += 6;
        continue;
      }
    }
    out[w++] = tmp[i++];
  }
  out[w] = '\0';
  free(tmp);

  size_t start = 0;
  while (out[start] == ' ' || out[start] == '\t' || out[start] == '\r' ||
         out[start] == '\n')
    start++;
  size_t end = w;
  while (end > start && (out[end - 1] == ' ' || out[end - 1] == '\t' ||
                         out[end - 1] == '\r' || out[end - 1] == '\n'))
    end--;
  memmove(out, out + start, end - start);
  out[end - start] = '\0';
  return out;
}

/** 从收件箱页提取 data-email="xxx@yyy" */
static char *mh_extract_address(const char *html) {
  const char *p = mh_find_ci(html, "data-email=\"");
  if (!p)
    return NULL;
  p += strlen("data-email=\"");
  const char *end = strchr(p, '"');
  if (!end || !memchr(p, '@', (size_t)(end - p)))
    return NULL;
  size_t len = (size_t)(end - p);
  char *addr = (char *)malloc(len + 1);
  if (!addr)
    return NULL;
  memcpy(addr, p, len);
  addr[len] = '\0';
  return addr;
}

/** 提取行内指定 class 的 td 文本（去标签 + 解码实体） */
static char *mh_extract_td(const char *row, const char *row_end,
                           const char *cls) {
  char pat[64];
  snprintf(pat, sizeof(pat), "<td class=\"%s\">", cls);
  const char *p = mh_memfind_ci(row, (size_t)(row_end - row), pat);
  if (!p)
    return tm_strdup("");
  p += strlen(pat);
  const char *end = mh_memfind_ci(p, (size_t)(row_end - p), "</td>");
  if (!end)
    return tm_strdup("");
  return mh_strip_tags(p, (size_t)(end - p));
}

/** 在 Cookie 表中查找同名项 */
static int mh_ck_find(mh_cookie_t *tab, int n, const char *k) {
  for (int i = 0; i < n; i++) {
    if (strcmp(tab[i].k, k) == 0)
      return i;
  }
  return -1;
}

/** 解析 Cookie 头并入表（同名覆盖），返回新的表长 */
static int mh_ck_merge(mh_cookie_t *tab, int n, const char *hdr) {
  if (!hdr || !hdr[0])
    return n;
  const char *p = hdr;
  while (*p) {
    while (*p == ' ' || *p == '\t' || *p == ';')
      p++;
    if (!*p)
      break;
    const char *semi = strchr(p, ';');
    const char *end = semi ? semi : p + strlen(p);
    const char *eq = (const char *)memchr(p, '=', (size_t)(end - p));
    if (!eq || eq >= end) {
      p = semi ? semi + 1 : end;
      continue;
    }
    const char *ks = p;
    const char *vs = eq + 1;
    size_t klen = (size_t)(eq - ks);
    size_t vlen = (size_t)(end - vs);
    while (klen > 0 && (ks[klen - 1] == ' ' || ks[klen - 1] == '\t'))
      klen--;
    while (vlen > 0 && (vs[vlen - 1] == ' ' || vs[vlen - 1] == '\t'))
      vlen--;
    if (klen == 0 || klen >= sizeof(tab[0].k) || vlen >= sizeof(tab[0].v)) {
      p = semi ? semi + 1 : end;
      continue;
    }
    char key[64];
    memcpy(key, ks, klen);
    key[klen] = '\0';
    int ix = mh_ck_find(tab, n, key);
    if (ix < 0) {
      if (n >= MH_MAX_COOKIES)
        return n;
      ix = n++;
      strcpy(tab[ix].k, key);
    }
    memcpy(tab[ix].v, vs, vlen);
    tab[ix].v[vlen] = '\0';
    p = semi ? semi + 1 : end;
  }
  return n;
}

/** 合并两段 Cookie 头（同名以后者为准） */
static char *mh_cookie_merge(const char *a, const char *b) {
  mh_cookie_t tab[MH_MAX_COOKIES];
  int n = 0;
  n = mh_ck_merge(tab, n, a);
  n = mh_ck_merge(tab, n, b);

  size_t cap = 1;
  for (int i = 0; i < n; i++)
    cap += strlen(tab[i].k) + strlen(tab[i].v) + 3;
  char *out = (char *)malloc(cap);
  if (!out)
    return NULL;
  size_t o = 0;
  for (int i = 0; i < n; i++) {
    if (i > 0) {
      out[o++] = ';';
      out[o++] = ' ';
    }
    size_t klen = strlen(tab[i].k);
    size_t vlen = strlen(tab[i].v);
    memcpy(out + o, tab[i].k, klen);
    o += klen;
    out[o++] = '=';
    memcpy(out + o, tab[i].v, vlen);
    o += vlen;
  }
  out[o] = '\0';
  return out;
}

/** 请求 mohmal 页面（可显式携带 Cookie；follow_redirect 控制是否跟随 302） */
static tm_http_response_t *mh_request(tm_http_method_t method, const char *path,
                                      const char *cookie, const char *referer,
                                      int follow_redirect) {
  size_t need = strlen(MH_BASE) + strlen(path) + 1;
  char *url = (char *)malloc(need);
  if (!url)
    return NULL;
  snprintf(url, need, "%s%s", MH_BASE, path);

  char *cookie_line = NULL;
  if (cookie && cookie[0]) {
    size_t n = strlen(cookie) + 16;
    cookie_line = (char *)malloc(n);
    if (!cookie_line) {
      free(url);
      return NULL;
    }
    snprintf(cookie_line, n, "Cookie: %s", cookie);
  }

  const char *headers[] = {
      "Accept: text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
      "Accept-Language: en-US,en;q=0.9", referer, cookie_line, NULL};
  tm_http_response_t *resp =
      follow_redirect
          ? tm_http_request(method, url, headers, NULL, 20)
          : tm_http_request_no_redirect(method, url, headers, NULL, 20);
  free(cookie_line);
  free(url);
  return resp;
}

/** 匿名创建 mohmal 邮箱：首页建会话 → create/random 分配地址 */
tm_email_info_t *tm_provider_mohmal_generate(void) {
  tm_http_response_t *home =
      mh_request(TM_HTTP_GET, "/en", NULL, MH_BASE "/en", 1);
  if (!home || home->status < 200 || home->status >= 300) {
    TM_LOG_ERR("mohmal: 首页请求失败 http %ld", home ? home->status : -1);
    tm_http_response_free(home);
    return NULL;
  }
  char *cookie = tm_strdup(home->cookies ? home->cookies : "");
  tm_http_response_free(home);
  if (!cookie)
    return NULL;

  /* 不跟随 302，从响应头收集 connect.sid */
  tm_http_response_t *create =
      mh_request(TM_HTTP_POST, "/en/create/random", cookie, MH_BASE "/en", 0);
  if (!create) {
    TM_LOG_ERR("mohmal: 创建邮箱失败");
    free(cookie);
    return NULL;
  }
  char *merged =
      mh_cookie_merge(cookie, create->cookies ? create->cookies : "");
  tm_http_response_free(create);
  free(cookie);
  if (!merged || !merged[0]) {
    TM_LOG_ERR("mohmal: 未获取到会话 Cookie");
    free(merged);
    return NULL;
  }

  tm_http_response_t *inbox =
      mh_request(TM_HTTP_GET, "/en/inbox", merged, MH_BASE "/en", 1);
  if (!inbox || inbox->status < 200 || inbox->status >= 300) {
    TM_LOG_ERR("mohmal: 收件箱请求失败 http %ld", inbox ? inbox->status : -1);
    tm_http_response_free(inbox);
    free(merged);
    return NULL;
  }
  char *address = mh_extract_address(inbox->body ? inbox->body : "");
  tm_http_response_free(inbox);
  if (!address) {
    TM_LOG_ERR("mohmal: 收件箱页未返回邮箱地址");
    free(merged);
    return NULL;
  }

  tm_email_info_t *info = tm_email_info_new();
  if (!info) {
    free(address);
    free(merged);
    return NULL;
  }
  info->channel = CHANNEL_MOHMAL;
  info->email = address;
  info->token = merged;
  return info;
}

/** 获取 mohmal 邮件列表并逐封拉取正文 */
tm_email_t *tm_provider_mohmal_get_emails(const char *email, const char *token,
                                          int *count) {
  *count = 0;
  if (!token || !token[0]) {
    TM_LOG_ERR("mohmal: token 为空（缺少会话）");
    return NULL;
  }

  tm_http_response_t *inbox =
      mh_request(TM_HTTP_GET, "/en/inbox", token, MH_BASE "/en", 1);
  if (!inbox || inbox->status < 200 || inbox->status >= 300) {
    TM_LOG_ERR("mohmal: 获取邮件失败 http %ld", inbox ? inbox->status : -1);
    tm_http_response_free(inbox);
    return NULL;
  }
  const char *html = inbox->body ? inbox->body : "";
  size_t html_len = strlen(html);

  /* 先统计邮件行数，避免二次扫描分配 */
  int n = 0;
  {
    const char *p = html;
    while ((p = mh_memfind_ci(p, html_len - (size_t)(p - html),
                              "<tr data-msg-id=\"")) != NULL) {
      p += strlen("<tr data-msg-id=\"");
      n++;
    }
  }
  if (n <= 0) {
    tm_http_response_free(inbox);
    return NULL;
  }

  tm_email_t *emails = tm_emails_new(n);
  if (!emails) {
    *count = -1;
    tm_http_response_free(inbox);
    return NULL;
  }

  int out = 0;
  const char *p = html;
  while (out < n) {
    p = mh_memfind_ci(p, html_len - (size_t)(p - html), "<tr data-msg-id=\"");
    if (!p)
      break;
    const char *id_start = p + strlen("<tr data-msg-id=\"");
    const char *id_end = id_start;
    while (*id_end >= '0' && *id_end <= '9')
      id_end++;
    if (id_end == id_start) {
      p = id_start;
      continue;
    }
    size_t id_len = (size_t)(id_end - id_start);
    char *id = (char *)malloc(id_len + 1);
    if (!id)
      break;
    memcpy(id, id_start, id_len);
    id[id_len] = '\0';

    const char *tag_end = strchr(id_end, '>');
    const char *row = tag_end ? tag_end + 1 : NULL;
    const char *row_end =
        row ? mh_memfind_ci(row, html_len - (size_t)(row - html), "</tr>")
            : NULL;
    if (!row || !row_end) {
      free(id);
      break;
    }

    char *subject = mh_extract_td(row, row_end, "subject");
    char *date = mh_extract_td(row, row_end, "time");
    char *from = mh_extract_td(row, row_end, "sender");
    char *body_html = tm_strdup("");

    /* 详情页返回完整 HTML 邮件正文，单封失败不影响其余 */
    size_t need = strlen(id) + 32;
    char *path = (char *)malloc(need);
    if (path) {
      snprintf(path, need, "/en/message/%s", id);
      tm_http_response_t *detail =
          mh_request(TM_HTTP_GET, path, token, MH_BASE "/en/inbox", 1);
      free(path);
      if (detail && detail->status >= 200 && detail->status < 300 &&
          detail->body) {
        free(body_html);
        body_html = tm_strdup(detail->body);
      }
      tm_http_response_free(detail);
    }

    cJSON *flat = cJSON_CreateObject();
    cJSON_AddStringToObject(flat, "id", id);
    cJSON_AddStringToObject(flat, "from", from ? from : "");
    cJSON_AddStringToObject(flat, "to", email ? email : "");
    cJSON_AddStringToObject(flat, "subject", subject ? subject : "");
    cJSON_AddStringToObject(flat, "body", body_html ? body_html : "");
    cJSON_AddStringToObject(flat, "date", date ? date : "");
    emails[out++] = tm_normalize_email(flat, email ? email : "");
    cJSON_Delete(flat);
    free(subject);
    free(date);
    free(from);
    free(body_html);
    free(id);
    p = row_end + strlen("</tr>");
  }

  tm_http_response_free(inbox);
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

/**
 * Anonibox 渠道 — https://anonibox.com
 *
 * 纯 REST，免 key，Bearer token 认证，24h TTL：
 *   1. POST /api/inbox（body {}）→ 201 {address, token, expiresAt, ...}。
 *   2. GET /api/inbox/{address}/messages（Bearer）→ {messages:[{id,from,
 *      subject,receivedAt,preview,otp}]}。
 *   3. GET /api/inbox/{address}/messages/{id}（Bearer）→ 净化后的 text + html
 *      完整正文。
 * 读取凭据为创建时返回的 token。
 *
 * 坑：anonibox.com 对所有请求 307 重定向到 www.anonibox.com，跟随跨子域
 * 重定向会丢弃 Authorization 头导致 401，因此直接请求 www 主机；
 * 地址进路径段必须 URL 编码（@ → %40）。
 */
#include "tempmail_internal.h"
#include <curl/curl.h>

#define AB_BASE "https://www.anonibox.com/api"

/** anonibox 请求通用头：浏览器 UA + JSON（Bearer 按需追加） */
static char **ab_auth_headers(const char *token) {
  const char **h = (const char **)calloc(5, sizeof(char *));
  if (!h)
    return NULL;
  h[0] = "Accept: application/json";
  h[1] = "User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/"
         "537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36";
  size_t len = strlen(token) + 32;
  char *auth = (char *)malloc(len);
  if (!auth) {
    free(h);
    return NULL;
  }
  snprintf(auth, len, "Authorization: Bearer %s", token);
  h[2] = auth;
  h[3] = NULL;
  return (char **)h;
}

static void ab_free_headers(char **h) {
  if (!h)
    return;
  free(h[2]);
  free(h);
}

/** 地址进入路径前 URL 编码（curl_easy_escape：@ → %40） */
static char *ab_escape(const char *s) {
  if (!s)
    return tm_strdup("");
  CURL *c = curl_easy_init();
  if (!c)
    return tm_strdup(s);
  char *e = curl_easy_escape(c, s, 0);
  curl_easy_cleanup(c);
  if (!e)
    return tm_strdup(s);
  char *d = tm_strdup(e);
  curl_free(e);
  return d;
}

/** 匿名创建 anonibox 邮箱（24h TTL） */
tm_email_info_t *tm_provider_anonibox_generate(void) {
  char **headers = ab_auth_headers("");
  if (!headers)
    return NULL;
  tm_http_response_t *resp = tm_http_request(TM_HTTP_POST, AB_BASE "/inbox",
                                             (const char **)headers, "{}", 20);
  ab_free_headers(headers);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("anonibox: 创建失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  tm_http_response_free(resp);
  if (!root)
    return NULL;

  const char *address =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(root, "address"), "");
  const char *token =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(root, "token"), "");
  if (!address[0] || !token[0]) {
    TM_LOG_ERR("anonibox: 创建响应缺少 address 或 token");
    cJSON_Delete(root);
    return NULL;
  }

  tm_email_info_t *info = tm_email_info_new();
  if (!info) {
    cJSON_Delete(root);
    return NULL;
  }
  info->channel = CHANNEL_ANONIBOX;
  info->email = tm_strdup(address);
  info->token = tm_strdup(token);
  cJSON_Delete(root);
  return info;
}

/** 获取 anonibox 邮件列表并逐封拉取完整正文 */
tm_email_t *tm_provider_anonibox_get_emails(const char *email,
                                            const char *token, int *count) {
  *count = 0;
  if (!email || !email[0]) {
    TM_LOG_ERR("anonibox: 邮箱地址为空");
    return NULL;
  }
  if (!token || !token[0]) {
    TM_LOG_ERR("anonibox: token 缺失");
    return NULL;
  }

  char *enc = ab_escape(email);
  if (!enc)
    return NULL;
  size_t need = strlen(AB_BASE) + strlen(enc) + 32;
  char *url = (char *)malloc(need);
  if (!url) {
    free(enc);
    return NULL;
  }
  snprintf(url, need, "%s/inbox/%s/messages", AB_BASE, enc);

  char **headers = ab_auth_headers(token);
  if (!headers) {
    free(url);
    free(enc);
    return NULL;
  }
  tm_http_response_t *resp =
      tm_http_request(TM_HTTP_GET, url, (const char **)headers, NULL, 20);
  ab_free_headers(headers);
  free(url);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("anonibox: 列表请求失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    free(enc);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  tm_http_response_free(resp);
  if (!root) {
    free(enc);
    return NULL;
  }

  cJSON *messages = cJSON_GetObjectItemCaseSensitive(root, "messages");
  int n = cJSON_IsArray(messages) ? cJSON_GetArraySize(messages) : 0;
  if (n <= 0) {
    cJSON_Delete(root);
    free(enc);
    return NULL;
  }

  tm_email_t *emails = tm_emails_new(n);
  if (!emails) {
    *count = -1;
    cJSON_Delete(root);
    free(enc);
    return NULL;
  }

  int out = 0;
  for (int i = 0; i < n; i++) {
    cJSON *item = cJSON_GetArrayItem(messages, i);
    const char *id = TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "id"), "");
    char *text = tm_strdup("");
    char *html = tm_strdup("");
    if (!text || !html) {
      free(text);
      free(html);
      continue;
    }

    /* 详情提供净化后的 text + html 完整正文，单封失败不影响其余 */
    if (id[0]) {
      size_t dneed =
          strlen(AB_BASE) + strlen(enc) + strlen(id) + 40;
      char *durl = (char *)malloc(dneed);
      if (durl) {
        snprintf(durl, dneed, "%s/inbox/%s/messages/%s", AB_BASE, enc, id);
        char **dheaders = ab_auth_headers(token);
        if (dheaders) {
          tm_http_response_t *detail =
              tm_http_request(TM_HTTP_GET, durl, (const char **)dheaders, NULL,
                              20);
          ab_free_headers(dheaders);
          if (detail && detail->status >= 200 && detail->status < 300 &&
              detail->body) {
            cJSON *droot = cJSON_Parse(detail->body);
            if (droot) {
              const char *dtext =
                  TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(droot, "text"), "");
              const char *dhtml =
                  TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(droot, "html"), "");
              if (dtext[0]) {
                free(text);
                text = tm_strdup(dtext);
              }
              if (dhtml[0]) {
                free(html);
                html = tm_strdup(dhtml);
              }
              cJSON_Delete(droot);
            }
          }
          tm_http_response_free(detail);
        }
        free(durl);
      }
    }
    if (!text)
      text = tm_strdup("");
    if (!html)
      html = tm_strdup("");

    cJSON *flat = cJSON_CreateObject();
    cJSON_AddStringToObject(flat, "id", id);
    cJSON_AddStringToObject(
        flat, "from",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "from"), ""));
    cJSON_AddStringToObject(flat, "to", email);
    cJSON_AddStringToObject(
        flat, "subject",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "subject"), ""));
    cJSON_AddStringToObject(flat, "text", text ? text : "");
    cJSON_AddStringToObject(flat, "html", html ? html : "");
    cJSON_AddStringToObject(
        flat, "receivedAt",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "receivedAt"), ""));
    emails[out++] = tm_normalize_email(flat, email);
    cJSON_Delete(flat);
    free(text);
    free(html);
  }

  cJSON_Delete(root);
  free(enc);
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

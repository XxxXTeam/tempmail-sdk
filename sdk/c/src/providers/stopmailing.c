/**
 * StopMailing 渠道 — https://stopmailing.net
 *
 * 创建 POST /api/emails（匿名，默认 10 分钟 TTL）→ email.address；
 * 收件 GET /api/emails/{address}/messages 列摘要（已带 body），
 * 逐封 GET /api/emails/{address}/messages/{id} 取 body + body_html。
 * 地址本身即读取凭据，token 可为空。
 *
 * 注意：服务端 JSON 字符串内存在未转义控制字符（裸换行），
 * 标准解析会失败，解析前需净化。
 */
#include "tempmail_internal.h"

#define SP_BASE "https://stopmailing.net/api"

/** 仅在 JSON 字符串字面量内转义裸控制字符，跳过已转义序列 */
static char *sp_sanitize_json(const char *raw) {
  if (!raw)
    return NULL;
  size_t len = strlen(raw);
  char *out = (char *)malloc(len * 2 + 1);
  if (!out)
    return NULL;

  size_t o = 0;
  int in_string = 0;
  int escaped = 0;
  for (size_t i = 0; i < len; i++) {
    char c = raw[i];
    if (in_string) {
      if (escaped) {
        escaped = 0;
        out[o++] = c;
        continue;
      }
      switch (c) {
      case '\\':
        escaped = 1;
        out[o++] = c;
        break;
      case '"':
        in_string = 0;
        out[o++] = c;
        break;
      case '\n':
        out[o++] = '\\';
        out[o++] = 'n';
        break;
      case '\r':
        out[o++] = '\\';
        out[o++] = 'r';
        break;
      case '\t':
        out[o++] = '\\';
        out[o++] = 't';
        break;
      default:
        out[o++] = c;
        break;
      }
      continue;
    }
    if (c == '"')
      in_string = 1;
    out[o++] = c;
  }
  out[o] = '\0';
  return out;
}

/** 请求 JSON 并返回净化后的根对象（需 cJSON_Delete） */
static cJSON *sp_get_json(const char *url) {
  const char *headers[] = {"Accept: application/json", NULL};
  tm_http_response_t *resp =
      tm_http_request(TM_HTTP_GET, url, headers, NULL, 20);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("stopmailing: 请求失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  char *clean = sp_sanitize_json(resp->body);
  tm_http_response_free(resp);
  if (!clean)
    return NULL;
  cJSON *root = cJSON_Parse(clean);
  free(clean);
  return root;
}

/** 匿名创建 stopmailing 邮箱：地址本身即读取凭据 */
tm_email_info_t *tm_provider_stopmailing_generate(void) {
  const char *headers[] = {"Accept: application/json", NULL};
  tm_http_response_t *resp =
      tm_http_request(TM_HTTP_POST, SP_BASE "/emails", headers, NULL, 20);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("stopmailing: 创建失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  char *clean = sp_sanitize_json(resp->body);
  tm_http_response_free(resp);
  if (!clean)
    return NULL;
  cJSON *root = cJSON_Parse(clean);
  free(clean);
  if (!root)
    return NULL;

  cJSON *email_obj = cJSON_GetObjectItemCaseSensitive(root, "email");
  const char *address =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(email_obj, "address"), "");
  if (!address[0]) {
    TM_LOG_ERR("stopmailing: 创建响应缺少地址");
    cJSON_Delete(root);
    return NULL;
  }

  tm_email_info_t *info = tm_email_info_new();
  if (!info) {
    cJSON_Delete(root);
    return NULL;
  }
  info->channel = CHANNEL_STOPMAILING;
  info->email = tm_strdup(address);
  info->token = tm_strdup("");
  cJSON_Delete(root);
  return info;
}

/** 获取邮件列表并逐封补全正文 */
tm_email_t *tm_provider_stopmailing_get_emails(const char *email,
                                               const char *token, int *count) {
  (void)token;
  *count = 0;
  if (!email || !email[0])
    return NULL;

  size_t need = strlen(SP_BASE) + strlen(email) + 24;
  char *url = (char *)malloc(need);
  if (!url)
    return NULL;
  snprintf(url, need, "%s/emails/%s/messages", SP_BASE, email);
  cJSON *root = sp_get_json(url);
  free(url);
  if (!root)
    return NULL;

  cJSON *messages = cJSON_GetObjectItemCaseSensitive(root, "messages");
  int n = cJSON_IsArray(messages) ? cJSON_GetArraySize(messages) : 0;
  if (n <= 0) {
    cJSON_Delete(root);
    return NULL;
  }

  tm_email_t *emails = tm_emails_new(n);
  if (!emails) {
    *count = -1;
    cJSON_Delete(root);
    return NULL;
  }

  int out = 0;
  for (int i = 0; i < n; i++) {
    cJSON *item = cJSON_GetArrayItem(messages, i);
    const char *message_id =
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "id"), "");
    const char *body_text =
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "body"), "");
    char *body_copy = tm_strdup(body_text);
    char *html_copy = tm_strdup("");
    if (!body_copy || !html_copy) {
      free(body_copy);
      free(html_copy);
      continue;
    }

    /* 详情接口提供 text + html 双版本，单封失败不影响其余 */
    if (message_id[0]) {
      size_t dneed = strlen(SP_BASE) + strlen(email) + strlen(message_id) + 32;
      char *durl = (char *)malloc(dneed);
      if (durl) {
        snprintf(durl, dneed, "%s/emails/%s/messages/%s", SP_BASE, email,
                 message_id);
        cJSON *detail = sp_get_json(durl);
        free(durl);
        if (detail) {
          const char *dbody =
              TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(detail, "body"), "");
          const char *dhtml = TM_JSON_STR(
              cJSON_GetObjectItemCaseSensitive(detail, "body_html"), "");
          if (dbody[0]) {
            free(body_copy);
            body_copy = tm_strdup(dbody);
          }
          if (dhtml[0]) {
            free(html_copy);
            html_copy = tm_strdup(dhtml);
          }
          cJSON_Delete(detail);
        }
      }
    }
    if (!body_copy)
      body_copy = tm_strdup("");
    if (!html_copy)
      html_copy = tm_strdup("");

    cJSON *flat = cJSON_CreateObject();
    cJSON_AddStringToObject(flat, "id", message_id);
    cJSON_AddStringToObject(
        flat, "from",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "from"), ""));
    cJSON_AddStringToObject(
        flat, "to",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "to"), ""));
    cJSON_AddStringToObject(
        flat, "subject",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "subject"), ""));
    cJSON_AddStringToObject(flat, "body", body_copy ? body_copy : "");
    cJSON_AddStringToObject(flat, "html", html_copy ? html_copy : "");
    cJSON_AddStringToObject(
        flat, "date",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "date"), ""));
    emails[out++] = tm_normalize_email(flat, email ? email : "");
    cJSON_Delete(flat);
    free(body_copy);
    free(html_copy);
  }

  cJSON_Delete(root);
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

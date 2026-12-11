/**
 * TempMail.now 渠道 — https://tempmail.now
 *
 * 站点无正式 API：GET /api/temp_email?duration=30 创建会话并下发 Cookie，
 * 后续 GET /fetch_emails 凭 Cookie 读取整个收件箱（正文为 HTML，列表直接返回）。
 * Cookie 值即读取凭据；tm_http_request 无全局 Cookie 罐，按请求显式携带。
 */
#include "tempmail_internal.h"

#define TMN_BASE "https://tempmail.now"

/** 创建 30 分钟会话并保存 Cookie */
tm_email_info_t *tm_provider_tempmail_now_generate(void) {
  const char *headers[] = {"Accept: application/json", NULL};
  tm_http_response_t *resp = tm_http_request(
      TM_HTTP_GET, TMN_BASE "/api/temp_email?duration=30", headers, NULL, 20);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("tempmail.now: 创建失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  const char *cookie = resp->cookies;
  char *cookie_copy = (cookie && cookie[0]) ? tm_strdup(cookie) : NULL;
  tm_http_response_free(resp);
  if (!root)
    return NULL;

  const char *address =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(root, "email"), "");
  if (!address[0] || !cookie_copy) {
    TM_LOG_ERR("tempmail.now: 创建响应不完整");
    free(cookie_copy);
    cJSON_Delete(root);
    return NULL;
  }
  tm_email_info_t *info = tm_email_info_new();
  if (!info) {
    free(cookie_copy);
    cJSON_Delete(root);
    return NULL;
  }
  info->channel = CHANNEL_TEMPMAIL_NOW;
  info->email = tm_strdup(address);
  info->token = cookie_copy;
  cJSON_Delete(root);
  return info;
}

/** 凭 Cookie 读取收件箱 */
tm_email_t *tm_provider_tempmail_now_get_emails(const char *email,
                                                const char *token, int *count) {
  *count = 0;
  if (!token || !token[0])
    return NULL;

  size_t need = strlen(token) + 16;
  char *line = (char *)malloc(need);
  if (!line)
    return NULL;
  snprintf(line, need, "Cookie: %s", token);
  const char *headers[] = {"Accept: application/json", line, NULL};
  tm_http_response_t *resp =
      tm_http_request(TM_HTTP_GET, TMN_BASE "/fetch_emails", headers, NULL, 20);
  free(line);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("tempmail.now: 获取邮件失败 http %ld",
               resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  tm_http_response_free(resp);
  if (!root)
    return NULL;

  cJSON *messages = cJSON_GetObjectItemCaseSensitive(root, "emails");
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

  for (int i = 0; i < n; i++) {
    cJSON *item = cJSON_GetArrayItem(messages, i);
    cJSON *flat = cJSON_CreateObject();
    cJSON_AddItemToObject(
        flat, "id",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(item, "id"), 1));
    cJSON_AddItemToObject(
        flat, "from",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(item, "from_address"),
                        1));
    cJSON_AddItemToObject(
        flat, "subject",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(item, "subject"), 1));
    cJSON_AddItemToObject(
        flat, "body",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(item, "body"), 1));
    cJSON_AddItemToObject(
        flat, "received_at",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(item, "received_at"),
                        1));
    cJSON_AddItemToObject(
        flat, "attachments",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(item, "attachments"),
                        1));
    emails[i] = tm_normalize_email(flat, email ? email : "");
    cJSON_Delete(flat);
  }

  cJSON_Delete(root);
  *count = n;
  return emails;
}

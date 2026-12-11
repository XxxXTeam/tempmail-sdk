/**
 * Agent Temp Mail 渠道 — https://agent-temp-mail.com
 *
 * 创建 POST /v1/bootstrap {} → address + private_key_pkcs8。
 * 收件 私钥作为 Bearer 令牌调用 POST /v1/easy 工具接口：
 *   list_messages 列摘要，get_message 取正文（仅纯文本）。
 */
#include "tempmail_internal.h"

#define ATM_BASE "https://agent-temp-mail.com"

static const char *atm_json_headers[] = {"Accept: application/json",
                                         "Content-Type: application/json",
                                         NULL};

/** 调用 /v1/easy 并返回需 cJSON_Delete 的 result 对象 */
static cJSON *atm_easy(const char *token, const char *body) {
  size_t n = strlen(token) + 32;
  char *line = (char *)malloc(n);
  if (!line)
    return NULL;
  snprintf(line, n, "Authorization: Bearer %s", token);
  const char *headers[] = {"Accept: application/json",
                           "Content-Type: application/json", line, NULL};
  tm_http_response_t *resp =
      tm_http_request(TM_HTTP_POST, ATM_BASE "/v1/easy", headers, body, 20);
  free(line);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("agent-temp-mail: 请求失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  tm_http_response_free(resp);
  if (!root)
    return NULL;
  cJSON *result = cJSON_GetObjectItemCaseSensitive(root, "result");
  cJSON *dup = cJSON_Duplicate(result, 1);
  cJSON_Delete(root);
  return dup;
}

/** 创建密钥派生地址，私钥即读取凭据 */
tm_email_info_t *tm_provider_agent_temp_mail_generate(void) {
  tm_http_response_t *resp =
      tm_http_request(TM_HTTP_POST, ATM_BASE "/v1/bootstrap", atm_json_headers,
                      "{}", 20);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("agent-temp-mail: 创建失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  tm_http_response_free(resp);
  if (!root)
    return NULL;

  const char *address =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(root, "address"), "");
  const char *key = TM_JSON_STR(
      cJSON_GetObjectItemCaseSensitive(root, "private_key_pkcs8"), "");
  if (!address[0] || !key[0]) {
    TM_LOG_ERR("agent-temp-mail: 创建响应不完整");
    cJSON_Delete(root);
    return NULL;
  }
  tm_email_info_t *info = tm_email_info_new();
  if (!info) {
    cJSON_Delete(root);
    return NULL;
  }
  info->channel = CHANNEL_AGENT_TEMP_MAIL;
  info->email = tm_strdup(address);
  info->token = tm_strdup(key);
  cJSON_Delete(root);
  return info;
}

/** 列出消息并逐封读取正文 */
tm_email_t *tm_provider_agent_temp_mail_get_emails(const char *email,
                                                   const char *token,
                                                   int *count) {
  *count = 0;
  if (!token || !token[0])
    return NULL;

  cJSON *page = atm_easy(token, "{\"tool\":\"list_messages\",\"arguments\":{}}");
  if (!page)
    return NULL;
  cJSON *messages = cJSON_GetObjectItemCaseSensitive(page, "messages");
  int n = cJSON_IsArray(messages) ? cJSON_GetArraySize(messages) : 0;
  if (n <= 0) {
    cJSON_Delete(page);
    return NULL;
  }

  tm_email_t *emails = tm_emails_new(n);
  if (!emails) {
    *count = -1;
    cJSON_Delete(page);
    return NULL;
  }

  int out = 0;
  for (int i = 0; i < n; i++) {
    cJSON *item = cJSON_GetArrayItem(messages, i);
    const char *message_id =
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "id"), "");
    if (!message_id[0])
      continue;

    size_t need = strlen(message_id) + 64;
    char *body = (char *)malloc(need);
    if (!body)
      continue;
    snprintf(body, need,
             "{\"tool\":\"get_message\",\"arguments\":{\"message_id\":\"%s\"}}",
             message_id);
    cJSON *raw = atm_easy(token, body);
    free(body);
    if (!raw)
      continue;

    cJSON *flat = cJSON_CreateObject();
    cJSON_AddItemToObject(
        flat, "id",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(raw, "id"), 1));
    cJSON_AddItemToObject(
        flat, "from",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(raw, "sender"), 1));
    cJSON_AddItemToObject(
        flat, "subject",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(raw, "subject"), 1));
    cJSON_AddItemToObject(
        flat, "text",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(raw, "text"), 1));
    cJSON_AddItemToObject(
        flat, "received_at",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(raw, "received_at"),
                        1));
    emails[out++] = tm_normalize_email(flat, email ? email : "");
    cJSON_Delete(flat);
    cJSON_Delete(raw);
  }

  cJSON_Delete(page);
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

/**
 * TempMail.ai 渠道 — https://www.tempmail.ai
 *
 * 创建 POST /api/v1/accounts {} → address + password；
 *      POST /api/v1/token {address,password} → Bearer 令牌。
 * 收件 GET /api/v1/messages 列摘要，GET /api/v1/messages/{id} 取正文。
 */
#include "tempmail_internal.h"

#define TAI_BASE "https://www.tempmail.ai/api/v1"

static const char *tai_json_headers[] = {"Accept: application/json",
                                         "Content-Type: application/json",
                                         NULL};

/** 带 Bearer 令牌读取 JSON，返回需 cJSON_Delete 的根对象 */
static cJSON *tai_get_json(const char *url, const char *token) {
  size_t n = strlen(token) + 32;
  char *line = (char *)malloc(n);
  if (!line)
    return NULL;
  snprintf(line, n, "Authorization: Bearer %s", token);
  const char *headers[] = {"Accept: application/json", line, NULL};
  tm_http_response_t *resp =
      tm_http_request(TM_HTTP_GET, url, headers, NULL, 20);
  free(line);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("tempmail.ai: 请求失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  tm_http_response_free(resp);
  return root;
}

/** 创建邮箱并换取读取令牌 */
tm_email_info_t *tm_provider_tempmail_ai_generate(void) {
  tm_http_response_t *create = tm_http_request(
      TM_HTTP_POST, TAI_BASE "/accounts", tai_json_headers, "{}", 20);
  if (!create || create->status < 200 || create->status >= 300) {
    TM_LOG_ERR("tempmail.ai: 创建失败 http %ld",
               create ? create->status : -1);
    tm_http_response_free(create);
    return NULL;
  }
  cJSON *account = cJSON_Parse(create->body);
  tm_http_response_free(create);
  if (!account)
    return NULL;

  const char *address =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(account, "address"), "");
  const char *password =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(account, "password"), "");
  if (!address[0] || !password[0]) {
    TM_LOG_ERR("tempmail.ai: 创建响应不完整");
    cJSON_Delete(account);
    return NULL;
  }

  size_t need = strlen(address) + strlen(password) + 64;
  char *body = (char *)malloc(need);
  if (!body) {
    cJSON_Delete(account);
    return NULL;
  }
  snprintf(body, need, "{\"address\":\"%s\",\"password\":\"%s\"}", address,
           password);
  tm_http_response_t *token_resp = tm_http_request(
      TM_HTTP_POST, TAI_BASE "/token", tai_json_headers, body, 20);
  free(body);
  if (!token_resp || token_resp->status < 200 || token_resp->status >= 300) {
    TM_LOG_ERR("tempmail.ai: 换取令牌失败 http %ld",
               token_resp ? token_resp->status : -1);
    tm_http_response_free(token_resp);
    cJSON_Delete(account);
    return NULL;
  }
  cJSON *token_root = cJSON_Parse(token_resp->body);
  tm_http_response_free(token_resp);
  if (!token_root) {
    cJSON_Delete(account);
    return NULL;
  }
  const char *token =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(token_root, "token"), "");
  if (!token[0]) {
    TM_LOG_ERR("tempmail.ai: 未获取到令牌");
    cJSON_Delete(token_root);
    cJSON_Delete(account);
    return NULL;
  }

  tm_email_info_t *info = tm_email_info_new();
  if (info) {
    info->channel = CHANNEL_TEMPMAIL_AI;
    info->email = tm_strdup(address);
    info->token = tm_strdup(token);
  }
  cJSON_Delete(token_root);
  cJSON_Delete(account);
  return info;
}

/** 读取邮件列表并逐封拉取正文 */
tm_email_t *tm_provider_tempmail_ai_get_emails(const char *email,
                                               const char *token, int *count) {
  *count = 0;
  if (!token || !token[0])
    return NULL;

  cJSON *list = tai_get_json(TAI_BASE "/messages", token);
  if (!list)
    return NULL;
  cJSON *items = cJSON_GetObjectItemCaseSensitive(list, "items");
  int n = cJSON_IsArray(items) ? cJSON_GetArraySize(items) : 0;
  if (n <= 0) {
    cJSON_Delete(list);
    return NULL;
  }

  tm_email_t *emails = tm_emails_new(n);
  if (!emails) {
    *count = -1;
    cJSON_Delete(list);
    return NULL;
  }

  int out = 0;
  for (int i = 0; i < n; i++) {
    cJSON *item = cJSON_GetArrayItem(items, i);
    const char *message_id =
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "id"), "");
    if (!message_id[0])
      continue;

    size_t need = strlen(TAI_BASE) + strlen(message_id) + 24;
    char *url = (char *)malloc(need);
    if (!url)
      continue;
    snprintf(url, need, "%s/messages/%s", TAI_BASE, message_id);
    cJSON *raw = tai_get_json(url, token);
    free(url);
    if (!raw)
      continue;

    cJSON *flat = cJSON_CreateObject();
    cJSON_AddItemToObject(
        flat, "id",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(raw, "id"), 1));
    cJSON_AddItemToObject(
        flat, "from",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(raw, "from"), 1));
    cJSON_AddItemToObject(
        flat, "subject",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(raw, "subject"), 1));
    cJSON_AddItemToObject(
        flat, "text",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(raw, "text"), 1));
    cJSON_AddItemToObject(
        flat, "html",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(raw, "html"), 1));
    cJSON_AddItemToObject(
        flat, "created_at",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(raw, "created_at"), 1));
    cJSON_AddItemToObject(
        flat, "attachments",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(raw, "attachments"), 1));
    emails[out++] = tm_normalize_email(flat, email ? email : "");
    cJSON_Delete(flat);
    cJSON_Delete(raw);
  }

  cJSON_Delete(list);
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

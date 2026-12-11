/**
 * ZoroMail 渠道 — https://zoromail.com
 *
 * 会话式 JSON API：POST /api.php 携带 op 操作码。
 * 创建 op=generate → email + Bearer token；收件 op=inbox 列摘要，
 * op=message 取正文。需带 Origin/Referer 通过站点来源校验。
 */
#include "tempmail_internal.h"

#define ZM_API "https://zoromail.com/api.php"

/** 调用 api.php，返回需 cJSON_Delete 的根对象（ok 非 true 视为失败） */
static cJSON *zm_call(const char *payload, const char *token) {
  char *line = NULL;
  if (token && token[0]) {
    size_t n = strlen(token) + 32;
    line = (char *)malloc(n);
    if (!line)
      return NULL;
    snprintf(line, n, "Authorization: Bearer %s", token);
  }
  const char *headers[] = {"Accept: application/json",
                           "Content-Type: application/json",
                           "Origin: https://zoromail.com",
                           "Referer: https://zoromail.com/", line, NULL};
  tm_http_response_t *resp =
      tm_http_request(TM_HTTP_POST, ZM_API, headers, payload, 20);
  free(line);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("zoromail: 请求失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  tm_http_response_free(resp);
  if (!root)
    return NULL;
  cJSON *ok = cJSON_GetObjectItemCaseSensitive(root, "ok");
  if (!cJSON_IsTrue(ok)) {
    TM_LOG_ERR("zoromail: 服务返回失败");
    cJSON_Delete(root);
    return NULL;
  }
  return root;
}

/** 创建邮箱，返回的 token 即后续读取凭据 */
tm_email_info_t *tm_provider_zoromail_generate(void) {
  cJSON *root = zm_call("{\"op\":\"generate\"}", NULL);
  if (!root)
    return NULL;
  const char *address =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(root, "email"), "");
  const char *token =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(root, "token"), "");
  if (!address[0] || !token[0]) {
    TM_LOG_ERR("zoromail: 创建响应不完整");
    cJSON_Delete(root);
    return NULL;
  }
  tm_email_info_t *info = tm_email_info_new();
  if (!info) {
    cJSON_Delete(root);
    return NULL;
  }
  info->channel = CHANNEL_ZOROMAIL;
  info->email = tm_strdup(address);
  info->token = tm_strdup(token);
  cJSON_Delete(root);
  return info;
}

/** 读取邮件列表并逐封拉取正文 */
tm_email_t *tm_provider_zoromail_get_emails(const char *email,
                                            const char *token, int *count) {
  *count = 0;
  if (!token || !token[0])
    return NULL;

  cJSON *inbox = zm_call("{\"op\":\"inbox\"}", token);
  if (!inbox)
    return NULL;
  cJSON *messages = cJSON_GetObjectItemCaseSensitive(inbox, "messages");
  int n = cJSON_IsArray(messages) ? cJSON_GetArraySize(messages) : 0;
  if (n <= 0) {
    cJSON_Delete(inbox);
    return NULL;
  }

  tm_email_t *emails = tm_emails_new(n);
  if (!emails) {
    *count = -1;
    cJSON_Delete(inbox);
    return NULL;
  }

  int out = 0;
  for (int i = 0; i < n; i++) {
    cJSON *item = cJSON_GetArrayItem(messages, i);
    cJSON *id_item = cJSON_GetObjectItemCaseSensitive(item, "id");
    if (!cJSON_IsNumber(id_item))
      continue;

    char body[96];
    snprintf(body, sizeof(body), "{\"op\":\"message\",\"id\":%d}",
             id_item->valueint);
    cJSON *detail = zm_call(body, token);
    if (!detail)
      continue;

    cJSON *flat = cJSON_CreateObject();
    cJSON_AddItemToObject(
        flat, "id",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "id"), 1));
    cJSON_AddItemToObject(
        flat, "from",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "from"), 1));
    cJSON_AddItemToObject(
        flat, "subject",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "subject"), 1));
    cJSON_AddItemToObject(
        flat, "text",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "body_text"),
                        1));
    cJSON_AddItemToObject(
        flat, "html",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "body_html"),
                        1));
    cJSON_AddItemToObject(
        flat, "received_at",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "received_at"),
                        1));
    cJSON_AddItemToObject(
        flat, "attachments",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "attachments"),
                        1));
    emails[out++] = tm_normalize_email(flat, email ? email : "");
    cJSON_Delete(flat);
    cJSON_Delete(detail);
  }

  cJSON_Delete(inbox);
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

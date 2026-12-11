/**
 * YelMail 渠道 — https://yelmail.com
 *
 * 创建 POST /api/v1/inboxes（匿名）→ data.inbox{id,address} + data.token；
 * 令牌内部存 "<id>|<token>"。
 * 收件 GET /api/v1/inboxes/{id}/messages（X-Inbox-Token 头）列摘要，
 * 逐封 GET /api/v1/messages/{id} 取正文。
 */
#include "tempmail_internal.h"

#define YM_BASE "https://yelmail.com/api/v1"

static const char *ym_json_headers[] = {"Accept: application/json",
                                        "Content-Type: application/json", NULL};

/** 带 X-Inbox-Token 头读取 JSON，返回需 cJSON_Delete 的根对象 */
static cJSON *ym_get_json(const char *url, const char *inbox_token) {
  size_t n = strlen(inbox_token) + 32;
  char *line = (char *)malloc(n);
  if (!line)
    return NULL;
  snprintf(line, n, "X-Inbox-Token: %s", inbox_token);
  const char *headers[] = {"Accept: application/json", line, NULL};
  tm_http_response_t *resp =
      tm_http_request(TM_HTTP_GET, url, headers, NULL, 20);
  free(line);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("yelmail: 请求失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  tm_http_response_free(resp);
  return root;
}

/** 匿名创建收件箱，返回地址与读取令牌 */
tm_email_info_t *tm_provider_yelmail_generate(void) {
  tm_http_response_t *resp = tm_http_request(TM_HTTP_POST, YM_BASE "/inboxes",
                                             ym_json_headers, "{}", 20);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("yelmail: 创建失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  tm_http_response_free(resp);
  if (!root)
    return NULL;

  cJSON *data = cJSON_GetObjectItemCaseSensitive(root, "data");
  cJSON *inbox = cJSON_GetObjectItemCaseSensitive(data, "inbox");
  const char *token =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(data, "token"), "");
  const char *address =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(inbox, "address"), "");
  const char *id =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(inbox, "id"), "");
  if (!token[0] || !address[0] || !id[0]) {
    TM_LOG_ERR("yelmail: 创建响应不完整");
    cJSON_Delete(root);
    return NULL;
  }

  size_t need = strlen(id) + strlen(token) + 2;
  char *combo = (char *)malloc(need);
  tm_email_info_t *info = tm_email_info_new();
  if (!combo || !info) {
    free(combo);
    tm_free_email_info(info);
    cJSON_Delete(root);
    return NULL;
  }
  snprintf(combo, need, "%s|%s", id, token);
  info->channel = CHANNEL_YELMAIL;
  info->email = tm_strdup(address);
  info->token = combo;
  cJSON_Delete(root);
  return info;
}

/** 读取摘要列表并逐封拉取正文 */
tm_email_t *tm_provider_yelmail_get_emails(const char *email, const char *token,
                                           int *count) {
  *count = 0;
  if (!token || !token[0])
    return NULL;

  const char *sep = strchr(token, '|');
  if (!sep || sep == token || !sep[1])
    return NULL;
  size_t id_len = (size_t)(sep - token);
  char *inbox_id = (char *)malloc(id_len + 1);
  if (!inbox_id)
    return NULL;
  memcpy(inbox_id, token, id_len);
  inbox_id[id_len] = '\0';
  const char *inbox_token = sep + 1;

  size_t need = strlen(YM_BASE) + id_len + 32;
  char *url = (char *)malloc(need);
  if (!url) {
    free(inbox_id);
    return NULL;
  }
  snprintf(url, need, "%s/inboxes/%s/messages", YM_BASE, inbox_id);
  cJSON *root = ym_get_json(url, inbox_token);
  free(url);
  free(inbox_id);
  if (!root)
    return NULL;

  cJSON *data = cJSON_GetObjectItemCaseSensitive(root, "data");
  cJSON *items = cJSON_GetObjectItemCaseSensitive(data, "items");
  int n = cJSON_IsArray(items) ? cJSON_GetArraySize(items) : 0;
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
    cJSON *item = cJSON_GetArrayItem(items, i);
    const char *message_id =
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "id"), "");
    if (!message_id[0])
      continue;

    size_t dneed = strlen(YM_BASE) + strlen(message_id) + 24;
    char *durl = (char *)malloc(dneed);
    if (!durl)
      continue;
    snprintf(durl, dneed, "%s/messages/%s", YM_BASE, message_id);
    cJSON *detail_root = ym_get_json(durl, inbox_token);
    free(durl);
    if (!detail_root)
      continue;
    cJSON *detail = cJSON_GetObjectItemCaseSensitive(detail_root, "data");
    if (!detail) {
      cJSON_Delete(detail_root);
      continue;
    }

    cJSON *from_obj = cJSON_GetObjectItemCaseSensitive(detail, "from");
    const char *from_addr = "";
    if (cJSON_IsObject(from_obj))
      from_addr = TM_JSON_STR(
          cJSON_GetObjectItemCaseSensitive(from_obj, "address"), "");
    else if (cJSON_IsString(from_obj))
      from_addr = from_obj->valuestring;

    cJSON *flat = cJSON_CreateObject();
    cJSON_AddItemToObject(
        flat, "id",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "id"), 1));
    cJSON_AddStringToObject(flat, "from", from_addr);
    cJSON_AddItemToObject(
        flat, "subject",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "subject"), 1));
    cJSON_AddItemToObject(
        flat, "text",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "text"), 1));
    cJSON_AddItemToObject(
        flat, "html",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "html"), 1));
    cJSON_AddItemToObject(
        flat, "received_at",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "receivedAt"),
                        1));
    cJSON_AddItemToObject(
        flat, "attachments",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(detail, "attachments"),
                        1));
    emails[out++] = tm_normalize_email(flat, email ? email : "");
    cJSON_Delete(flat);
    cJSON_Delete(detail_root);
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

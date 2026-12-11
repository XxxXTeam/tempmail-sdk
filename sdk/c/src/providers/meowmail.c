/**
 * MeowMail 渠道 — https://meowmail.in
 *
 * 创建 POST /api/v1/inboxes（body {}，默认域名 catpost.site，TTL 1 小时）
 * → data.address；
 * 收件 GET /api/v1/inboxes/{address}/emails 列摘要，
 * 逐封 GET /api/v1/emails/{id} 取 text_body + html_body。
 * 读取端点免密钥，地址本身即凭据。
 */
#include "tempmail_internal.h"

#define MW_BASE "https://api.meowmail.in/api/v1"

static const char *mw_json_headers[] = {"Accept: application/json",
                                        "Content-Type: application/json", NULL};

/** 请求 JSON 并返回根对象（需 cJSON_Delete） */
static cJSON *mw_get_json(const char *url) {
  tm_http_response_t *resp =
      tm_http_request(TM_HTTP_GET, url, mw_json_headers, NULL, 20);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("meowmail: 请求失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  tm_http_response_free(resp);
  return root;
}

/** 匿名创建 meowmail 邮箱（默认随机域名） */
tm_email_info_t *tm_provider_meowmail_generate(void) {
  tm_http_response_t *resp = tm_http_request(TM_HTTP_POST, MW_BASE "/inboxes",
                                             mw_json_headers, "{}", 20);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("meowmail: 创建失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  tm_http_response_free(resp);
  if (!root)
    return NULL;

  cJSON *data = cJSON_GetObjectItemCaseSensitive(root, "data");
  const char *address =
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(data, "address"), "");
  if (!address[0]) {
    TM_LOG_ERR("meowmail: 创建响应缺少地址");
    cJSON_Delete(root);
    return NULL;
  }

  tm_email_info_t *info = tm_email_info_new();
  if (!info) {
    cJSON_Delete(root);
    return NULL;
  }
  info->channel = CHANNEL_MEOWMAIL;
  info->email = tm_strdup(address);
  info->token = tm_strdup("");
  cJSON_Delete(root);
  return info;
}

/** 获取邮件列表并逐封补全正文 */
tm_email_t *tm_provider_meowmail_get_emails(const char *email,
                                            const char *token, int *count) {
  (void)token;
  *count = 0;
  if (!email || !email[0])
    return NULL;

  size_t need = strlen(MW_BASE) + strlen(email) + 24;
  char *url = (char *)malloc(need);
  if (!url)
    return NULL;
  snprintf(url, need, "%s/inboxes/%s/emails", MW_BASE, email);
  cJSON *root = mw_get_json(url);
  free(url);
  if (!root)
    return NULL;

  cJSON *data = cJSON_GetObjectItemCaseSensitive(root, "data");
  int n = cJSON_IsArray(data) ? cJSON_GetArraySize(data) : 0;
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
    cJSON *item = cJSON_GetArrayItem(data, i);
    const char *message_id =
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "id"), "");
    char *text_body = tm_strdup("");
    char *html_body = tm_strdup("");
    if (!text_body || !html_body) {
      free(text_body);
      free(html_body);
      continue;
    }

    /* 详情接口提供 text_body + html_body，单封失败不影响其余 */
    if (message_id[0]) {
      size_t dneed = strlen(MW_BASE) + strlen(message_id) + 24;
      char *durl = (char *)malloc(dneed);
      if (durl) {
        snprintf(durl, dneed, "%s/emails/%s", MW_BASE, message_id);
        cJSON *detail = mw_get_json(durl);
        free(durl);
        if (detail) {
          cJSON *ddata = cJSON_GetObjectItemCaseSensitive(detail, "data");
          const char *dtext = TM_JSON_STR(
              cJSON_GetObjectItemCaseSensitive(ddata, "text_body"), "");
          const char *dhtml = TM_JSON_STR(
              cJSON_GetObjectItemCaseSensitive(ddata, "html_body"), "");
          free(text_body);
          text_body = tm_strdup(dtext);
          free(html_body);
          html_body = tm_strdup(dhtml);
          cJSON_Delete(detail);
        }
      }
    }
    if (!text_body)
      text_body = tm_strdup("");
    if (!html_body)
      html_body = tm_strdup("");

    const char *to_addr =
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "address"), "");
    cJSON *flat = cJSON_CreateObject();
    cJSON_AddStringToObject(flat, "id", message_id);
    cJSON_AddStringToObject(
        flat, "from",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "sender"), ""));
    cJSON_AddStringToObject(flat, "to", to_addr[0] ? to_addr : email);
    cJSON_AddStringToObject(
        flat, "subject",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "subject"), ""));
    cJSON_AddStringToObject(flat, "body", text_body ? text_body : "");
    cJSON_AddStringToObject(flat, "html", html_body ? html_body : "");
    cJSON_AddStringToObject(
        flat, "received_at",
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "received_at"), ""));
    emails[out++] = tm_normalize_email(flat, email ? email : "");
    cJSON_Delete(flat);
    free(text_body);
    free(html_body);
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

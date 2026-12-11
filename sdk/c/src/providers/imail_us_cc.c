/**
 * imail 渠道 — https://imail.us.cc
 *
 * 创建 POST /v1/inbox（可带 domain）→ address + access_token。
 * 收件 GET /v1/inbox/{address}/messages?full=1&token=...（列表已含 text/html）。
 * 服务支持 imail.us.cc / rerouter.online / agpm.eu.cc / indev.eu.cc 等域名。
 */
#include "tempmail_internal.h"

#define IMAIL_BASE "https://imail.us.cc/v1"

static const char *imail_json_headers[] = {"Accept: application/json",
                                           "Content-Type: application/json",
                                           NULL};

/* MSVC 无 POSIX strcasecmp（Windows 下 LNK2019 链接失败） */
#ifdef _WIN32
#define strcasecmp _stricmp
#else
#include <strings.h>
#endif

/** 判断域名是否在服务公开域名池内 */
static int imail_domain_ok(const char *domain) {
  return domain &&
         (!strcasecmp(domain, "imail.us.cc") ||
          !strcasecmp(domain, "rerouter.online") ||
          !strcasecmp(domain, "agpm.eu.cc") ||
          !strcasecmp(domain, "indev.eu.cc"));
}

/** URL 组件百分号编码（返回需 free 的字符串） */
static char *imail_urlencode(const char *s) {
  static const char hex[] = "0123456789ABCDEF";
  size_t n = strlen(s);
  char *out = (char *)malloc(n * 3 + 1);
  if (!out)
    return NULL;
  size_t j = 0;
  for (size_t i = 0; i < n; i++) {
    unsigned char c = (unsigned char)s[i];
    if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
        (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' ||
        c == '~') {
      out[j++] = (char)c;
    } else {
      out[j++] = '%';
      out[j++] = hex[c >> 4];
      out[j++] = hex[c & 0x0F];
    }
  }
  out[j] = '\0';
  return out;
}

/** 创建邮箱，可选在服务支持的指定域名上生成 */
tm_email_info_t *tm_provider_imail_us_cc_generate(const char *domain) {
  const char *body = "{}";
  char bodybuf[320];
  if (imail_domain_ok(domain)) {
    snprintf(bodybuf, sizeof(bodybuf), "{\"domain\":\"%s\"}", domain);
    body = bodybuf;
  }
  tm_http_response_t *resp = tm_http_request(
      TM_HTTP_POST, IMAIL_BASE "/inbox", imail_json_headers, body, 20);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("imail: 创建失败 http %ld", resp ? resp->status : -1);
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
      TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(root, "access_token"), "");
  if (!address[0] || !token[0]) {
    TM_LOG_ERR("imail: 创建响应不完整");
    cJSON_Delete(root);
    return NULL;
  }
  tm_email_info_t *info = tm_email_info_new();
  if (!info) {
    cJSON_Delete(root);
    return NULL;
  }
  info->channel = CHANNEL_IMAIL_US_CC;
  info->email = tm_strdup(address);
  info->token = tm_strdup(token);
  cJSON_Delete(root);
  return info;
}

/** 以 full=1 读取邮件列表（含正文） */
tm_email_t *tm_provider_imail_us_cc_get_emails(const char *email,
                                               const char *token, int *count) {
  *count = 0;
  if (!email || !email[0] || !token || !token[0])
    return NULL;

  char *enc_email = imail_urlencode(email);
  char *enc_token = imail_urlencode(token);
  if (!enc_email || !enc_token) {
    free(enc_email);
    free(enc_token);
    return NULL;
  }
  size_t need = strlen(IMAIL_BASE) + strlen(enc_email) + strlen(enc_token) + 64;
  char *url = (char *)malloc(need);
  if (!url) {
    free(enc_email);
    free(enc_token);
    return NULL;
  }
  snprintf(url, need, "%s/inbox/%s/messages?full=1&token=%s", IMAIL_BASE,
           enc_email, enc_token);
  free(enc_email);
  free(enc_token);

  const char *headers[] = {"Accept: application/json", NULL};
  tm_http_response_t *resp =
      tm_http_request(TM_HTTP_GET, url, headers, NULL, 20);
  free(url);
  if (!resp || resp->status < 200 || resp->status >= 300) {
    TM_LOG_ERR("imail: 获取邮件失败 http %ld", resp ? resp->status : -1);
    tm_http_response_free(resp);
    return NULL;
  }
  cJSON *root = cJSON_Parse(resp->body);
  tm_http_response_free(resp);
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

  for (int i = 0; i < n; i++) {
    cJSON *item = cJSON_GetArrayItem(messages, i);
    const char *from_addr =
        TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "from"), "");
    if (!from_addr[0])
      from_addr =
          TM_JSON_STR(cJSON_GetObjectItemCaseSensitive(item, "from_name"), "");

    cJSON *flat = cJSON_CreateObject();
    cJSON_AddItemToObject(
        flat, "id",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(item, "id"), 1));
    cJSON_AddStringToObject(flat, "from", from_addr);
    cJSON_AddItemToObject(
        flat, "subject",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(item, "subject"), 1));
    cJSON_AddItemToObject(
        flat, "text",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(item, "text"), 1));
    cJSON_AddItemToObject(
        flat, "html",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(item, "html"), 1));
    cJSON_AddItemToObject(
        flat, "received_at",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(item, "received_at"),
                        1));
    cJSON_AddItemToObject(
        flat, "attachments",
        cJSON_Duplicate(cJSON_GetObjectItemCaseSensitive(item, "attachments"),
                        1));
    emails[i] = tm_normalize_email(flat, email);
    cJSON_Delete(flat);
  }

  cJSON_Delete(root);
  *count = n;
  return emails;
}

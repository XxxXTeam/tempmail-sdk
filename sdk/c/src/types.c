/**
 * 类型相关的工具函数
 */

#include "tempmail_internal.h"

/* 渠道名称字符串映射 */
static const char *channel_names[] = {
    "tempmail",
    "tempmail-cn",
    "ta-easy",
    "10minute-one",
    "xghff-com",
    "oqqaj-com",
    "psovv-com",
    "dbwot-com",
    "ygwpr-com",
    "imxwe-com",
    "linshiyou",
    "tempmail-lol",
    "chatgpt-org-uk",
    "temp-mail-io",
    "mail-cx",
    "ddker-com",
    "catchmail",
    "catchmail-mailistry",
    "catchmail-zeppost",
    "mailforspam",
    "mailforspam-tempmail-io",
    "mailforspam-disposable",
    "tempmailc",
    "mailnesia",
    "mailticking",
    "throwawaymail",
    "tempmail-fish",
    "neighbours-sh",
    "shitty-email",
    "tempmailpro",
    "devmail-uk",
    "inboxkitten",
    "cleantempmail",
    "getnada",
    "1vpn-net",
    "abematv-com",
    "abematv-net",
    "abematv-org",
    "aceh-cc",
    "bangkabelitung-net",
    "cctruyen-com",
    "getnada-com",
    "getnada-email",
    "getnada-net",
    "jawatengah-net",
    "jawatimur-net",
    "kalimantantimur-net",
    "luxury345-com",
    "pehol-com",
    "ptruyen-com",
    "riau-net",
    "seokey-org",
    "sulawesiselatan-net",
    "sumaterabarat-net",
    "sumaterautara-net",
    "villatogel-com",
    "mail123",
    "mail10s",
    "tempfastmail",
    "1sec-mail",
    "fakemail",
    "openinbox",
    "inboxes",
    "uncorreotemporal",
    "awamail",
    "mail-tm",
    "web-library-net",
    "dropmail",
    "guerrillamail",
    "guerrillamail-com",
    "maildrop",
    "smail-pw",
    "vip-215",
    "fake-legal",
    "imgui-de",
    "pulsewebmenu-de",
    "moakt",
    "drmail-in",
    "teml-net",
    "tmpeml-com",
    "tmpbox-net",
    "moakt-cc",
    "disbox-net",
    "tmpmail-org",
    "tmpmail-net",
    "tmails-net",
    "disbox-org",
    "moakt-co",
    "moakt-ws",
    "tmail-ws",
    "bareed-ws",
    "email10min",
    "linshi-co",
    "harakirimail",
    "jqkjqk-xyz",
    "lyhlevi-com",
    "tempmail-plus",
    "fexpost-com",
    "fexbox-org",
    "mailbox-in-ua",
    "rover-info",
    "chitthi-in",
    "fextemp-com",
    "any-pink",
    "merepost-com",
    "tempmail-lol-v2",
    "tempgbox",
    "emailnator",
    "temporam",
    "neighbours",
    "sharklasers",
    "sharklasers-com",
    "grr-la",
    "grr-la-com",
    "guerrillamail-info",
    "spam4me",
    "guerrillamail-net",
    "guerrillamail-org",
    "guerrillamailblock",
    "guerrillamail-com-www",
    "tempy-email",
    "fmail",
    "ockito",
    "anonbox",
    "duckmail",
    "mailinator",
    "tempmail365",
    "tempinbox",
    "byom",
    "anonymmail",
    "eyepaste",
    "mail-sunls",
    "expressinboxhub",
    "lroid",
    "haribu",
    "rootsh",
    "fake-email-site",
    "mailgolem",
    "best-temp-mail",
    "disposablemail-app",
    "mailtemp-cc",
    "minuteinbox",
    "mailcatch",
    "tempemail-co",
    "altmails",
    "tempemail-info",
    "smailpro",
    "tempmailten",
    "maildrop-cc",
    "10minutemail-net",
    "linshiyouxiang-net",
    "tempmail-fyi",
    "disposablemail-com",
    "tempp-mails",
    "emailtemp-org",
    "mytempmail-cc",
    "mail-td",
    "mailhole-de",
    "tmail-link",
    "24mail-chacuo",
    "nimail",
    "freecustom",
    "17666688-shop",
    "282mail-com",
    "blackhole-djurby-se",
    "block-bdea-cc",
    "bsdu32-buzz",
    "b-smelly-cc",
    "carlton183-changeip-net",
    "dea-soon-it",
    "disposable-al-sudani-com",
    "disposable-nogonad-nl",
    "doxu243-buzz",
    "easyme-pro",
    "ebs-com-ar",
    "etgdev-de",
    "fwd2m-eszett-es",
    "jama-trenet-eu",
    "j-fairuse-org",
    "layueming-pics",
    "m-887-at",
    "m8r-davidfuhr-de",
    "m8r-mcasal-com",
    "mail-bentrask-com",
    "mail-fsmash-org",
    "mailinatorzz-mooo-com",
    "mi-meon-be",
    "mingyuekeji-online",
    "mingyueming-click",
    "mingyueming-shop",
    "mingyukeji-lol",
    "mn-curppa-com",
    "m-nik-me",
    "mtmdev-com",
    "nospam-thurstons-us",
    "notfond-404-mn",
    "null-k3vin-net",
    "nuxh62-space",
    "proid-cloud-ip-cc",
    "ramjane-mooo-com",
    "rauxa-seny-cat",
    "really-istrash-com",
    "sbook-pics",
    "spam-hortuk-ovh",
    "sp-woot-at",
    "test-unergie-com",
    "torch-yi-org",
    "t-zibet-net",
    "xue32-buzz",
    "apihz",
    "sogetthis-com",
    "bobmail-info",
    "suremail-info",
    "binkmail-com",
    "veryrealemail-com",
    "mailmomy",
    "chammy-info",
    "thisisnotmyrealemail-com",
    "notmailinator-com",
    "spamhereplease-com",
    "sendspamhere-com",
    "sendfree-org",
    "junk-beats-org",
    "junk-ihmehl-com",
    "junk-noplay-org",
    "junk-vanillasystem-com",
    "spam-jasonpearce-com",
    "fish-skytale-net",
    "spam-mccrew-com",
    "dropmail-click",
    "spam-coroiu-com",
    "spam-deluser-net",
    "spam-dhsf-net",
    "spam-lucatnt-com",
    "spam-lyceum-life-com-ru",
    "spam-netpirates-net",
    "spam-no-ip-net",
    "spam-ozh-org",
    "spam-pyphus-org",
    "spam-shep-pw",
    "spam-wtf-at",
    "spam-wulczer-org",
    "crap-kakadua-net",
    "spam-janlugt-nl",
    "min-burningfish-net",
    "sink-fblay-com",
    "tempgmailer",
    "temp-mail-org",
    "xkx-me",
    "mailcat-ai",
    "tempgo-email",
    "restmail-net",
    "dropmail-me",
    "ten-minute-mail-net",
    "tempmails-io",
    "shitpost-email",
    "smails",
    "tempmailportal",
    "huskmail",
    "zerodrop",
    "firetempmail",
    "nullmail",
    "tenmin-app",
    "mtempmail",
    "tempmail-ee",
    "temporarymail-com",
    "30minemail",
    "linshi-xyz",
    "crazymailing",
    "nukemail",
    "shadowmail",
    "flybymail",
    "nowtempmail",
    "clawdemail",
    "tempmail100",
    "tempmailto",
    "temp-mail-gg",
    "tmpkit",
    "internxt",
    "generator-email",
    "blondmail-com",
    "chapsmail-com",
    "clowmail-com",
    "dropjar-com",
    "fivermail-com",
    "getairmail-com",
    "getmule-com",
    "inboxbear-com",
    "replyloop-com",
    "temptami-com",
    "gimpmail-com",
    "givmail-com",
    "guysmail-com",
    "robot-mail-com",
    "tupmail-com",
    "vomoto-com",
    "uqu-me",
    "9k3r-com",
    "2famail-com",
    "xikemail-com",
    "fldubai-com",
    "niceground-shop",
    "glasswhitehub-com",
    "hubaiclass-org",
    "dummyinbox",
    "plainlykit",
    "mailboxtemp",
    "nextmail",
    "tsukaisutemail",
    "tempmailify",
    "grabmail",
    "tempmails-cc",
    "geniusgsm",
    "temp-tf",
    "anotherkevin-com",
    "alviongroup-cloud",
    "yelmail",
    "agent-temp-mail",
    "zoromail",
    "imail-us-cc",
    "tempmail-ai",
    "tempmail-now",
    "stopmailing",
    "meowmail",
    "mohmal",
    "anonibox",
    "txen-de",
    "burnermailbox",
};

const char *tm_channel_name(tm_channel_t channel) {
  /* 新增渠道按枚举值显式映射，避免历史 channel_names 下标错位影响新渠道 */
  switch (channel) {
  case CHANNEL_DUMMYINBOX:
    return "dummyinbox";
  case CHANNEL_PLAINLYKIT:
    return "plainlykit";
  case CHANNEL_MAILBOXTEMP:
    return "mailboxtemp";
  case CHANNEL_NEXTMAIL:
    return "nextmail";
  case CHANNEL_TSUKAISUTEMAIL:
    return "tsukaisutemail";
  case CHANNEL_TEMPMAILIFY:
    return "tempmailify";
  case CHANNEL_GRABMAIL:
    return "grabmail";
  case CHANNEL_TEMPMAILS_CC:
    return "tempmails-cc";
  case CHANNEL_GENIUSGSM:
    return "geniusgsm";
  case CHANNEL_TEMP_TF:
    return "temp-tf";
  case CHANNEL_ANOTHERKEVIN_COM:
    return "anotherkevin-com";
  case CHANNEL_ALVIONGROUP_CLOUD:
    return "alviongroup-cloud";
  case CHANNEL_YELMAIL:
    return "yelmail";
  case CHANNEL_AGENT_TEMP_MAIL:
    return "agent-temp-mail";
  case CHANNEL_ZOROMAIL:
    return "zoromail";
  case CHANNEL_IMAIL_US_CC:
    return "imail-us-cc";
  case CHANNEL_TEMPMAIL_AI:
    return "tempmail-ai";
  case CHANNEL_TEMPMAIL_NOW:
    return "tempmail-now";
  case CHANNEL_STOPMAILING:
    return "stopmailing";
  case CHANNEL_MEOWMAIL:
    return "meowmail";
  case CHANNEL_MOHMAL:
    return "mohmal";
  case CHANNEL_ANONIBOX:
    return "anonibox";
  case CHANNEL_TXEN_DE:
    return "txen-de";
  case CHANNEL_BURNERMAILBOX:
    return "burnermailbox";
  default:
    break;
  }
  if (channel >= 0 &&
      (size_t)channel < sizeof(channel_names) / sizeof(channel_names[0])) {
    return channel_names[channel];
  }
  return "unknown";
}

char *tm_strdup(const char *s) {
  if (!s) {
    char *empty = (char *)malloc(1);
    if (empty)
      empty[0] = '\0';
    return empty;
  }
  size_t len = strlen(s);
  char *dup = (char *)malloc(len + 1);
  if (dup) {
    memcpy(dup, s, len + 1);
  }
  return dup;
}

char *tm_json_get_str(const cJSON *obj, const char **keys, int key_count) {
  for (int i = 0; i < key_count; i++) {
    const cJSON *item = cJSON_GetObjectItemCaseSensitive(obj, keys[i]);
    if (cJSON_IsString(item) && item->valuestring) {
      return tm_strdup(item->valuestring);
    }
    if (cJSON_IsNumber(item)) {
      char buf[64];
      snprintf(buf, sizeof(buf), "%g", item->valuedouble);
      return tm_strdup(buf);
    }
  }
  return tm_strdup("");
}

tm_email_info_t *tm_email_info_new(void) {
  tm_email_info_t *info = (tm_email_info_t *)calloc(1, sizeof(tm_email_info_t));
  return info;
}

tm_email_t *tm_emails_new(int count) {
  if (count <= 0)
    return NULL;
  tm_email_t *emails = (tm_email_t *)calloc(count, sizeof(tm_email_t));
  return emails;
}

void tm_free_email_info(tm_email_info_t *info) {
  if (!info)
    return;
  free(info->email);
  free(info->token);
  free(info->created_at);
  free(info);
}

void tm_free_email(tm_email_t *email) {
  if (!email)
    return;
  free(email->id);
  free(email->from_addr);
  free(email->to);
  free(email->subject);
  free(email->text);
  free(email->html);
  free(email->date);
  if (email->attachments) {
    for (int i = 0; i < email->attachment_count; i++) {
      free(email->attachments[i].filename);
      free(email->attachments[i].content_type);
      free(email->attachments[i].url);
    }
    free(email->attachments);
  }
}

void tm_free_get_emails_result(tm_get_emails_result_t *result) {
  if (!result)
    return;
  free(result->email);
  free(result->error);
  if (result->emails) {
    for (int i = 0; i < result->email_count; i++) {
      tm_free_email(&result->emails[i]);
    }
    free(result->emails);
  }
  free(result);
}

tm_retry_config_t tm_default_retry_config(void) {
  tm_retry_config_t cfg;
  cfg.max_retries = 2;
  cfg.initial_delay_ms = 1000;
  cfg.max_delay_ms = 5000;
  cfg.timeout_secs = 15;
  return cfg;
}

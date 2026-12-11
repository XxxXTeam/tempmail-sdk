/**
 * 支持的临时邮箱渠道标识
 * 每个渠道对应一个第三方临时邮箱服务商
 */
export type Channel =
  | "tempmail"
  | "tempmail-cn"
  | "ta-easy"
  | "10minute-one"
  | "xghff-com"
  | "oqqaj-com"
  | "psovv-com"
  | "dbwot-com"
  | "ygwpr-com"
  | "imxwe-com"
  | "linshiyou"
  | "tempmail-lol"
  | "chatgpt-org-uk"
  | "temp-mail-io"
  | "mail-cx"
  | "ddker-com"
  | "catchmail"
  | "catchmail-mailistry"
  | "catchmail-zeppost"
  | "mailforspam"
  | "mailforspam-tempmail-io"
  | "mailforspam-disposable"
  | "tempmailc"
  | "mailnesia"
  | "mailticking"
  | "throwawaymail"
  | "tempmail-fish"
  | "neighbours-sh"
  | "shitty-email"
  | "tempmailpro"
  | "devmail-uk"
  | "cleantempmail"
  | "inboxkitten"
  | "getnada"
  | "1vpn-net"
  | "abematv-com"
  | "abematv-net"
  | "abematv-org"
  | "aceh-cc"
  | "bangkabelitung-net"
  | "cctruyen-com"
  | "getnada-com"
  | "getnada-email"
  | "getnada-net"
  | "jawatengah-net"
  | "jawatimur-net"
  | "kalimantantimur-net"
  | "luxury345-com"
  | "pehol-com"
  | "ptruyen-com"
  | "riau-net"
  | "seokey-org"
  | "sulawesiselatan-net"
  | "sumaterabarat-net"
  | "sumaterautara-net"
  | "villatogel-com"
  | "mail123"
  | "mail10s"
  | "tempfastmail"
  | "1sec-mail"
  | "fakemail"
  | "openinbox"
  | "inboxes"
  | "uncorreotemporal"
  | "awamail"
  | "mail-tm"
  | "web-library-net"
  | "dropmail"
  | "guerrillamail"
  | "guerrillamail-com"
  | "maildrop"
  | "smail-pw"
  | "vip-215"
  | "fake-legal"
  | "imgui-de"
  | "pulsewebmenu-de"
  | "moakt"
  | "drmail-in"
  | "teml-net"
  | "tmpeml-com"
  | "tmpbox-net"
  | "moakt-cc"
  | "disbox-net"
  | "tmpmail-org"
  | "tmpmail-net"
  | "tmails-net"
  | "disbox-org"
  | "moakt-co"
  | "moakt-ws"
  | "tmail-ws"
  | "bareed-ws"
  | "email10min"
  | "linshi-co"
  | "harakirimail"
  | "jqkjqk-xyz"
  | "lyhlevi-com"
  | "tempmail-plus"
  | "fexpost-com"
  | "fexbox-org"
  | "mailbox-in-ua"
  | "rover-info"
  | "chitthi-in"
  | "fextemp-com"
  | "any-pink"
  | "merepost-com"
  | "tempmail-lol-v2"
  | "tempgbox"
  | "emailnator"
  | "tempgmailer"
  | "temporam"
  | "neighbours"
  | "sharklasers"
  | "sharklasers-com"
  | "grr-la"
  | "grr-la-com"
  | "guerrillamail-info"
  | "spam4me"
  | "guerrillamail-net"
  | "guerrillamail-org"
  | "guerrillamailblock"
  | "guerrillamail-com-www"
  | "tempy-email"
  | "fmail"
  | "ockito"
  | "anonbox"
  | "duckmail"
  | "mailinator"
  | "tempmail365"
  | "tempinbox"
  | "byom"
  | "anonymmail"
  | "eyepaste"
  | "mail-sunls"
  | "expressinboxhub"
  | "lroid"
  | "haribu"
  | "rootsh"
  | "fake-email-site"
  | "mailgolem"
  | "best-temp-mail"
  | "disposablemail-app"
  | "mailtemp-cc"
  | "minuteinbox"
  | "mailcatch"
  | "tempemail-co"
  | "altmails"
  | "tempemail-info"
  | "smailpro"
  | "tempmailten"
  | "maildrop-cc"
  | "10minutemail-net"
  | "linshiyouxiang-net"
  | "tempmail-fyi"
  | "disposablemail-com"
  | "tempp-mails"
  | "emailtemp-org"
  | "mytempmail-cc"
  | "mail-td"
  | "mailhole-de"
  | "tmail-link"
  | "24mail-chacuo"
  | "nimail"
  | "freecustom"
  | "apihz"
  | "sogetthis-com"
  | "bobmail-info"
  | "suremail-info"
  | "binkmail-com"
  | "veryrealemail-com"
  | "mailmomy"
  | "chammy-info"
  | "thisisnotmyrealemail-com"
  | "notmailinator-com"
  | "spamhereplease-com"
  | "sendspamhere-com"
  | "sendfree-org"
  | "junk-beats-org"
  | "junk-ihmehl-com"
  | "junk-noplay-org"
  | "junk-vanillasystem-com"
  | "spam-jasonpearce-com"
  | "fish-skytale-net"
  | "spam-mccrew-com"
  | "dropmail-click"
  | "spam-coroiu-com"
  | "spam-deluser-net"
  | "spam-dhsf-net"
  | "spam-lucatnt-com"
  | "spam-lyceum-life-com-ru"
  | "spam-netpirates-net"
  | "spam-no-ip-net"
  | "spam-ozh-org"
  | "spam-pyphus-org"
  | "spam-shep-pw"
  | "spam-wtf-at"
  | "spam-wulczer-org"
  | "crap-kakadua-net"
  | "spam-janlugt-nl"
  | "min-burningfish-net"
  | "nospam-thurstons-us"
  | "null-k3vin-net"
  | "really-istrash-com"
  | "spam-hortuk-ovh"
  | "sink-fblay-com"
  | "etgdev-de"
  | "mtmdev-com"
  | "test-unergie-com"
  | "block-bdea-cc"
  | "torch-yi-org"
  | "carlton183-changeip-net"
  | "mail-fsmash-org"
  | "ebs-com-ar"
  | "jama-trenet-eu"
  | "blackhole-djurby-se"
  | "m8r-davidfuhr-de"
  | "mi-meon-be"
  | "m-nik-me"
  | "mail-bentrask-com"
  | "t-zibet-net"
  | "m8r-mcasal-com"
  | "ramjane-mooo-com"
  | "rauxa-seny-cat"
  | "sp-woot-at"
  | "fwd2m-eszett-es"
  | "m-887-at"
  | "17666688-shop"
  | "282mail-com"
  | "bsdu32-buzz"
  | "doxu243-buzz"
  | "easyme-pro"
  | "layueming-pics"
  | "mingyuekeji-online"
  | "mingyueming-click"
  | "mingyueming-shop"
  | "mingyukeji-lol"
  | "nuxh62-space"
  | "proid-cloud-ip-cc"
  | "sbook-pics"
  | "xue32-buzz"
  | "b-smelly-cc"
  | "dea-soon-it"
  | "disposable-al-sudani-com"
  | "disposable-nogonad-nl"
  | "j-fairuse-org"
  | "mn-curppa-com"
  | "mailinatorzz-mooo-com"
  | "notfond-404-mn"
  | "temp-mail-org"
  | "xkx-me"
  | "mailcat-ai"
  | "tempgo-email"
  | "restmail-net"
  | "dropmail-me"
  | "ten-minute-mail-net"
  | "tempmails-io"
  | "shitpost-email"
  | "smails"
  | "tempmailportal"
  | "huskmail"
  | "zerodrop"
  | "firetempmail"
  | "nullmail"
  | "tenmin-app"
  | "mtempmail"
  | "tempmail-ee"
  | "temporarymail-com"
  | "30minemail"
  | "linshi-xyz"
  | "crazymailing"
  | "nukemail"
  | "shadowmail"
  | "flybymail"
  | "nowtempmail"
  | "clawdemail"
  | "tempmail100"
  | "tempmailto"
  | "temp-mail-gg"
  | "tmpkit"
  | "internxt"
  | "generator-email"
  | "blondmail-com"
  | "chapsmail-com"
  | "clowmail-com"
  | "dropjar-com"
  | "fivermail-com"
  | "getairmail-com"
  | "getmule-com"
  | "inboxbear-com"
  | "replyloop-com"
  | "temptami-com"
  | "gimpmail-com"
  | "givmail-com"
  | "guysmail-com"
  | "robot-mail-com"
  | "tupmail-com"
  | "vomoto-com"
  | "uqu-me"
  | "9k3r-com"
  | "2famail-com"
  | "xikemail-com"
  | "fldubai-com"
  | "niceground-shop"
  | "glasswhitehub-com"
  | "hubaiclass-org"
  | "dummyinbox"
  | "plainlykit"
  | "mailboxtemp"
  | "nextmail"
  | "tsukaisutemail"
  | "tempmailify"
  | "grabmail"
  | "tempmails-cc"
  | "geniusgsm"
  | "temp-tf"
  | "anotherkevin-com"
  | "alviongroup-cloud"
  | "yelmail"
  | "agent-temp-mail"
  | "zoromail"
  | "imail-us-cc"
  | "tempmail-ai"
  | "tempmail-now"
  | "stopmailing"
  | "meowmail"
  | "mohmal"
  | "anonibox"
  | "txen-de"
  | "burnermailbox";

/**
 * 创建临时邮箱后返回的邮箱信息
 * Token 等认证信息由 SDK 内部维护，不对外暴露
 */
export interface EmailInfo {
  /** 创建该邮箱所使用的渠道 */
  channel: Channel;
  /** 临时邮箱地址 */
  email: string;
  /** 邮箱过期时间（ISO 8601 字符串或 Unix 时间戳） */
  expiresAt?: string | number;
  /** 邮箱创建时间（ISO 8601 字符串） */
  createdAt?: string;
}

/**
 * SDK 内部使用的邮箱信息，包含 token 等认证数据
 * 不对外导出，用户无法访问
 * @internal
 */
export interface InternalEmailInfo extends EmailInfo {
  /** 认证令牌，由 SDK 内部维护 */
  token?: string;
}

/**
 * 标准化邮件附件
 * 不同渠道的附件字段名不同，SDK 统一归一化为此结构
 */
export interface EmailAttachment {
  /** 附件文件名 */
  filename: string;
  /** 附件大小（字节） */
  size?: number;
  /** MIME 类型，如 application/pdf */
  contentType?: string;
  /** 附件下载地址 */
  url?: string;
}

/**
 * 标准化邮件格式 - 所有提供商返回统一结构
 */
export interface Email {
  /** 邮件唯一标识 */
  id: string;
  /** 发件人邮箱地址 */
  from: string;
  /** 收件人邮箱地址 */
  to: string;
  /** 邮件主题 */
  subject: string;
  /** 纯文本内容 */
  text: string;
  /** HTML 内容 */
  html: string;
  /** ISO 8601 格式的日期字符串 */
  date: string;
  /** 是否已读 */
  isRead: boolean;
  /** 附件列表 */
  attachments: EmailAttachment[];
}

/**
 * 获取邮件列表的返回结果
 * success 为 false 时表示请求失败（重试耗尽），emails 为空数组
 */
export interface GetEmailsResult {
  /** 所使用的渠道 */
  channel: Channel;
  /** 查询的邮箱地址 */
  email: string;
  /** 邮件列表，失败时为空数组 */
  emails: Email[];
  /** 请求是否成功，false 表示重试耗尽后仍失败 */
  success: boolean;
}

/**
 * 重试配置
 * SDK 内部对网络错误、超时、5xx 服务端错误自动重试
 * 4xx 客户端错误（如参数错误）不会重试
 *
 * @example
 * ```ts
 * // 自定义重试策略：最多重试 3 次，首次延迟 2 秒
 * const email = await generateEmail({
 *   channel: 'mail-tm',
 *   retry: { maxRetries: 3, initialDelay: 2000 },
 * });
 * ```
 */
export interface RetryConfig {
  /** 最大重试次数（不含首次请求），默认 2 */
  maxRetries?: number;
  /** 初始重试延迟（毫秒），采用指数退避策略，默认 1000 */
  initialDelay?: number;
  /** 最大重试延迟上限（毫秒），默认 5000 */
  maxDelay?: number;
  /** 单次请求超时时间（毫秒），默认 15000 */
  timeout?: number;
}

/**
 * 创建临时邮箱的选项
 *
 * @example
 * ```ts
 * // 使用指定渠道创建邮箱
 * const email = await generateEmail({ channel: 'mail-tm' });
 *
 * // 随机选择渠道
 * const email = await generateEmail();
 * ```
 */
export interface GenerateEmailOptions {
  /** 指定渠道，不传则随机选择 */
  channel?: Channel;
  /**
   * 为 false 时仅尝试 `channel` 指定的渠道，失败即返回 null，不 Fallback 到其他渠道。
   * 用于按渠道探测可用性。默认 true（保持原有「优先指定渠道、失败后试其他」行为）。
   */
  channelFallback?: boolean;
  /** 邮箱有效时长 */
  duration?: number;
  /** 指定邮箱域名或接入域名（如 `tempmail-cn` 自定义域名） */
  domain?: string | null;
  /**
   * 精确匹配邮箱后缀（如 "@gmail.com"）
   * 指定后仅尝试已知支持该后缀域名的渠道
   */
  suffix?: string;
  /**
   * 支持多个域名模糊匹配（如 ["outlook.com", "hotmail.com"]）
   * 指定后仅尝试已知支持这些域名的渠道（支持子域名匹配）
   */
  domains?: string[];
  /** 重试配置，不传则使用默认值（最多重试 2 次） */
  retry?: RetryConfig;
  /** 最大尝试渠道数，默认 20，超出后停止尝试 */
  maxChannelsTried?: number;
  /** 整体超时时间（毫秒），默认 60000（60秒），超出后停止尝试 */
  totalTimeout?: number;
}

/**
 * 获取邮件列表的选项
 * Channel/Email/Token 等由 SDK 从 EmailInfo 中自动获取，用户无需手动传递
 *
 * @example
 * ```ts
 * const info = await generateEmail({ channel: 'mail-tm' });
 * const result = await getEmails(info);
 * if (result.success && result.emails.length > 0) {
 *   console.log('收到邮件:', result.emails);
 * }
 * ```
 */
export interface GetEmailsOptions {
  /** 重试配置，不传则使用默认值（最多重试 2 次） */
  retry?: RetryConfig;
}

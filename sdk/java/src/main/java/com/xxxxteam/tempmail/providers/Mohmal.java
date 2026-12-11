package com.xxxxteam.tempmail.providers;

import com.xxxxteam.tempmail.Email;
import com.xxxxteam.tempmail.EmailInfo;
import com.xxxxteam.tempmail.HttpClient;
import com.xxxxteam.tempmail.HttpResult;
import com.xxxxteam.tempmail.Normalizer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mohmal 渠道 — https://www.mohmal.com
 *
 * <p>会话型（connect.sid Cookie）：GET /en 建立初始会话 → POST /en/create/random
 * 不跟随 302 并收集 connect.sid → GET /en/inbox 解析
 * {@code <div class="email" data-email="xxx@yyy">}。收信复用同一 Cookie 拉取
 * /en/inbox 的 {@code <tr data-msg-id="N">} 摘要，逐封 GET /en/message/{id}
 * 取完整 HTML 正文。</p>
 *
 * <p>会话隔离：本 SDK 的 {@link HttpClient} 未配置 Cookie 容器，token 保存完整
 * Cookie 请求头（"connect.sid=..."），读取时以请求级 Cookie 显式携带，互不串扰。</p>
 */
public final class Mohmal {

    private static final String BASE_URL = "https://www.mohmal.com";

    private static final String DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36 Edg/146.0.0.0";

    /** 收件箱页地址：{@code data-email="xxx@yyy"}。 */
    private static final String ADDRESS_RE = "data-email=\"([^\"]+@[^\"]+)\"";

    /** 邮件行：{@code <tr data-msg-id="N" class="unseen"> ... </tr>}。 */
    private static final Pattern ITEM_RE =
            Pattern.compile("(?is)<tr data-msg-id=\"(\\d+)\"[^>]*>(.*?)</tr>");

    /** 行内三列。 */
    private static final Pattern SUBJECT_RE =
            Pattern.compile("(?is)<td class=\"subject\">(.*?)</td>");
    private static final Pattern TIME_RE =
            Pattern.compile("(?is)<td class=\"time\">(.*?)</td>");
    private static final Pattern SENDER_RE =
            Pattern.compile("(?is)<td class=\"sender\">(.*?)</td>");
    private static final Pattern TAG_RE = Pattern.compile("<[^>]*>");

    private Mohmal() {
    }

    /**
     * 构造 mohmal 页面请求通用头。
     *
     * @param referer 来源页，可为空
     * @param cookie  Cookie 请求头，可为空
     * @return 请求头
     */
    private static Map<String, String> pageHeaders(String referer, String cookie) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        headers.put("Accept-Language", "en-US,en;q=0.9");
        headers.put("User-Agent", DEFAULT_UA);
        if (referer != null && !referer.isEmpty()) {
            headers.put("Referer", referer);
        }
        if (cookie != null && !cookie.isEmpty()) {
            headers.put("Cookie", cookie);
        }
        return headers;
    }

    /**
     * 去除 HTML 标签与常见实体，用于列表摘要字段。
     *
     * @param raw 原始 HTML 片段
     * @return 纯文本
     */
    private static String stripTags(String raw) {
        String text = TAG_RE.matcher(raw != null ? raw : "").replaceAll("");
        return text.replace("&amp;", "&")
                .replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&#039;", "'")
                .trim();
    }

    /**
     * 带会话拉取 /en/inbox 原始 HTML。
     *
     * @param cookie 完整 Cookie 请求头
     * @return 收件箱页 HTML
     */
    private static String fetchInbox(String cookie) {
        HttpResult resp = HttpClient.get(BASE_URL + "/en/inbox",
                pageHeaders(BASE_URL + "/en", cookie));
        if (!resp.isOk()) {
            throw new RuntimeException("mohmal: 读取收件箱失败 http " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        return resp.getBody();
    }

    /**
     * 匿名创建 mohmal 邮箱：首页建会话 → create/random 分配地址。
     *
     * @param channel 渠道标识
     * @return 邮箱信息（token 为完整 Cookie 请求头）
     */
    public static EmailInfo generate(String channel) {
        HttpResult home = HttpClient.get(BASE_URL + "/en", pageHeaders("", null));
        if (!home.isOk()) {
            throw new RuntimeException("mohmal: 首页请求失败 http " + home.getStatusCode()
                    + ": " + home.getBody().trim());
        }
        String cookie = ProviderUtil.extractAllCookies(home);

        // 不跟随 302，从响应头收集 connect.sid
        HttpResult create = HttpClient.postNoRedirect(BASE_URL + "/en/create/random",
                null, null, pageHeaders(BASE_URL + "/en", cookie));
        cookie = ProviderUtil.mergeCookieStrings(cookie,
                ProviderUtil.extractAllCookies(create));
        if (cookie.isEmpty()) {
            throw new RuntimeException("mohmal: 未获取到会话 Cookie");
        }

        String address = ProviderUtil.regexExtract(fetchInbox(cookie), ADDRESS_RE);
        if (address.isEmpty()) {
            throw new RuntimeException("mohmal: 收件箱页未返回邮箱地址");
        }
        return new EmailInfo(channel, address, cookie, null, null);
    }

    /**
     * 获取邮件列表并逐封拉取正文，单封详情失败时保留摘要。
     *
     * @param email 邮箱地址
     * @param token 创建时保存的完整 Cookie 请求头
     * @return 邮件列表
     */
    public static List<Email> getEmails(String email, String token) {
        String cookie = token != null ? token.trim() : "";
        if (cookie.isEmpty()) {
            throw new RuntimeException("mohmal: token 为空（缺少会话）");
        }
        String page = fetchInbox(cookie);
        List<Email> result = new ArrayList<>();
        Matcher rows = ITEM_RE.matcher(page);
        while (rows.find()) {
            String messageId = rows.group(1);
            String row = rows.group(2);
            String subject = "";
            String date = "";
            String from = "";
            Matcher m = SUBJECT_RE.matcher(row);
            if (m.find()) {
                subject = stripTags(m.group(1));
            }
            m = TIME_RE.matcher(row);
            if (m.find()) {
                date = stripTags(m.group(1));
            }
            m = SENDER_RE.matcher(row);
            if (m.find()) {
                from = stripTags(m.group(1));
            }
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", messageId);
            flat.put("from", from);
            flat.put("to", email);
            flat.put("subject", subject);
            flat.put("body", fetchMessage(cookie, messageId));
            flat.put("date", date);
            result.add(Normalizer.normalizeEmail(flat, email));
        }
        return result;
    }

    /**
     * 拉取单封正文（完整 HTML 邮件体），失败返回空串。
     *
     * @param cookie    完整 Cookie 请求头
     * @param messageId 邮件 ID
     * @return HTML 正文，失败返回空串
     */
    private static String fetchMessage(String cookie, String messageId) {
        try {
            HttpResult resp = HttpClient.get(BASE_URL + "/en/message/" + messageId,
                    pageHeaders(BASE_URL + "/en/inbox", cookie));
            return resp.isOk() ? resp.getBody() : "";
        } catch (RuntimeException e) {
            return "";
        }
    }
}

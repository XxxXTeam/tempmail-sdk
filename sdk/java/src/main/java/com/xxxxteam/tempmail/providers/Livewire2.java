package com.xxxxteam.tempmail.providers;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.xxxxteam.tempmail.Email;
import com.xxxxteam.tempmail.EmailInfo;
import com.xxxxteam.tempmail.HttpClient;
import com.xxxxteam.tempmail.HttpResult;
import com.xxxxteam.tempmail.Json;
import com.xxxxteam.tempmail.Normalizer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Livewire2 引擎 — txen.de 与 burnermailbox.com 共用的 Laravel Livewire 组件协议。
 *
 * <p>建箱流程（严格按序）：</p>
 * <ol>
 *   <li>GET base → 组件1（x-data 含 "in_app: true"）的 wire:initial-data 提供
 *       fingerprint + serverMemo（含 domains）+ CSRF（hidden input）。</li>
 *   <li>POST actions：syncInput user + callMethod setDomain。</li>
 *   <li>POST actions：callMethod create 建箱（失败经 effects.dispatches 报告）。</li>
 *   <li>GET mailbox → 组件2（x-data 含 "id: 0"）的 wire:initial-data。</li>
 *   <li>POST actions：fireEvent syncEmail [email]。</li>
 *   <li>POST app：fireEvent syncEmail + fetchMessages → 初始 messages，
 *       合并响应 serverMemo 后作为收信会话凭据。</li>
 * </ol>
 *
 * <p>收信：POST app fireEvent fetchMessages → serverMemo.data.messages，
 * 每项 {id,date,subject,sender_email,content}，content 即完整 HTML 正文，
 * 无需单独详情请求；响应中的 serverMemo 无需回存，使用初始保存的 memo 可重复轮询。</p>
 *
 * <p>协议坑：wire:initial-data 是 HTML 属性内的 JSON，属性值中的引号转义为
 * &quot;，必须先 HTML 反转义再解析；每次 POST 必须带 x-csrf-token 与
 * x-livewire: true 头；组件1 的 memo 在步骤 2/3 间需用响应的 data/checksum
 * 滚动合并；全程使用浏览器 UA。会话凭据序列化为 JSON 存入 token 字段
 * （Java String 无长度截断）。</p>
 */
public final class Livewire2 {

    /** 全程必须为浏览器 UA。 */
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36";

    /** wire:initial-data 属性值。 */
    private static final Pattern INITIAL_DATA_RE = Pattern.compile("wire:initial-data=\"([^\"]*)\"");

    /** hidden input 的 value（CSRF）。 */
    private static final Pattern HIDDEN_INPUT_RE = Pattern.compile("(?i)<input[^>]*type=[\"']hidden[\"'][^>]*>");
    private static final Pattern VALUE_RE = Pattern.compile("value=\"([^\"]*)\"");

    private static final String CHARS = "abcdefghijklmnopqrstuvwxyz0123456789";

    /**
     * 单次会话的可变上下文：CSRF 与滚动 Cookie。
     *
     * <p>Laravel 每次响应都会更新 session cookie；SDK HttpClient 无 Cookie 容器，
     * 因此必须把每个响应（含 POST）的 Set-Cookie 合并回来，否则建箱后的页面
     * 会按未建箱状态渲染。</p>
     */
    private static final class Ctx {
        String csrf = "";
        String cookies = "";
    }

    private Livewire2() {
    }

    /**
     * GET 页面并滚动合并响应 Cookie。
     *
     * @param ctx     会话上下文（cookies 就地更新）
     * @param url     目标 URL
     * @param referer 来源页，可为空
     * @param label   渠道标识（错误信息用）
     * @return 响应
     */
    private static HttpResult get(Ctx ctx, String url, String referer, String label) {
        HttpResult resp = HttpClient.get(url, pageHeaders(referer, ctx.cookies));
        ctx.cookies = ProviderUtil.mergeCookieStrings(ctx.cookies, ProviderUtil.extractAllCookies(resp));
        if (!resp.isOk()) {
            throw new RuntimeException("livewire2(" + label + "): GET " + url + " 失败 http "
                    + resp.getStatusCode() + ": " + resp.getBody().trim());
        }
        return resp;
    }

    /**
     * 构造页面 GET 请求通用头。
     *
     * @param referer 来源页，可为空
     * @param cookie  Cookie 请求头，可为空
     * @return 请求头
     */
    private static Map<String, String> pageHeaders(String referer, String cookie) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        headers.put("User-Agent", UA);
        if (referer != null && !referer.isEmpty()) {
            headers.put("Referer", referer);
        }
        if (cookie != null && !cookie.isEmpty()) {
            headers.put("Cookie", cookie);
        }
        return headers;
    }

    /**
     * 构造 Livewire update 端点 POST 通用头。
     *
     * @param csrf   CSRF token
     * @param cookie Cookie 请求头
     * @return 请求头
     */
    private static Map<String, String> postHeaders(String csrf, String cookie) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Accept", "text/html, application/json");
        headers.put("User-Agent", UA);
        headers.put("X-CSRF-TOKEN", csrf);
        headers.put("X-Livewire", "true");
        if (cookie != null && !cookie.isEmpty()) {
            headers.put("Cookie", cookie);
        }
        return headers;
    }

    /**
     * HTML 属性值反转义（wire:initial-data 内的 JSON 需先反转义再解析）。
     *
     * @param raw 属性原始值
     * @return 反转义后的文本
     */
    private static String unescapeHtml(String raw) {
        return raw.replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&#039;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
    }

    /**
     * 提取首个 hidden input 的 value（CSRF token）。
     *
     * @param page 页面 HTML
     * @return CSRF token
     */
    private static String findCsrf(String page) {
        Matcher tags = HIDDEN_INPUT_RE.matcher(page);
        while (tags.find()) {
            Matcher value = VALUE_RE.matcher(tags.group());
            if (value.find()) {
                return unescapeHtml(value.group(1));
            }
        }
        throw new RuntimeException("livewire2: 页面缺少 CSRF token");
    }

    /**
     * 按 x-data 标记提取组件 wire:initial-data（div 或 main 开标签）。
     *
     * <p>标记可在 wire:initial-data 之前或之后（不同站点属性顺序不同），
     * 因此从开标签起点扫描到开标签结束（引号感知跳过属性值内的 &gt;），
     * 在整个开标签内匹配 marker。</p>
     *
     * @param page   页面 HTML
     * @param marker x-data 中的标记（如 "in_app: true"）
     * @param label  渠道标识（错误信息用）
     * @return 反转义后的组件 JSON 字符串
     */
    private static String findComponent(String page, String marker, String label) {
        Matcher matcher = INITIAL_DATA_RE.matcher(page);
        while (matcher.find()) {
            int attrStart = matcher.start(1);
            int cut = Math.max(page.lastIndexOf("<div", attrStart), page.lastIndexOf("<main", attrStart));
            if (cut < 0 || page.substring(cut, attrStart).contains(">")) {
                continue;
            }
            // 开标签结束：从属性值结束向后扫到未在双引号内的 '>'（属性值内引号均为 &quot;）
            int openEnd = attrEndWithinOpenTag(page, matcher.end(1));
            String openTag = page.substring(cut, openEnd);
            if (openTag.contains("x-data") && openTag.contains(marker)) {
                return unescapeHtml(matcher.group(1));
            }
        }
        throw new RuntimeException("livewire2(" + label + "): 页面缺少 x-data 含 " + marker + " 的组件");
    }

    /**
     * 求包含指定属性值结束位置的开标签结束索引（含 '>'）。
     *
     * @param page        页面 HTML
     * @param fromAttrEnd 属性值结束索引（不含结束引号本身，指向结束引号位置）
     * @return 开标签结束索引（'>' 的位置 + 1）
     */
    private static int attrEndWithinOpenTag(String page, int fromAttrEnd) {
        boolean inQuote = false;
        for (int i = fromAttrEnd + 1; i < page.length(); i++) {
            char c = page.charAt(i);
            if (c == '"') {
                inQuote = !inQuote;
            } else if (c == '>' && !inQuote) {
                return i + 1;
            }
        }
        return page.length();
    }

    /**
     * 生成 4 位随机小写字母数字 id（Livewire updates payload）。
     *
     * @return 随机 id
     */
    private static String randomId() {
        StringBuilder sb = new StringBuilder(4);
        for (int i = 0; i < 4; i++) {
            sb.append(CHARS.charAt(ThreadLocalRandom.current().nextInt(CHARS.length())));
        }
        return sb.toString();
    }

    /**
     * 生成 6-15 位随机本地名。
     *
     * @return 随机本地名
     */
    private static String randomLocal() {
        int len = 6 + ThreadLocalRandom.current().nextInt(10);
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(CHARS.charAt(ThreadLocalRandom.current().nextInt(CHARS.length())));
        }
        return sb.toString();
    }

    /**
     * 构造单个 update payload。
     *
     * @param type   update 类型
     * @param payload payload 字典
     * @return update 对象
     */
    private static JsonObject update(String type, JsonObject payload) {
        JsonObject update = new JsonObject();
        update.addProperty("id", randomId());
        update.addProperty("type", type);
        update.add("payload", payload);
        return update;
    }

    /**
     * 构造 fireEvent update。
     *
     * @param event  事件名
     * @param params 事件参数
     * @return update 对象
     */
    private static JsonObject fireEvent(String event, String... params) {
        JsonObject payload = new JsonObject();
        payload.addProperty("id", randomId());
        payload.addProperty("event", event);
        JsonArray arr = new JsonArray();
        for (String param : params) {
            arr.add(param);
        }
        payload.add("params", arr);
        return update("fireEvent", payload);
    }

    /**
     * 构造 callMethod update。
     *
     * @param method 方法名
     * @param params 方法参数
     * @return update 对象
     */
    private static JsonObject callMethod(String method, String... params) {
        JsonObject payload = new JsonObject();
        payload.addProperty("id", randomId());
        payload.addProperty("method", method);
        JsonArray arr = new JsonArray();
        for (String param : params) {
            arr.add(param);
        }
        payload.add("params", arr);
        return update("callMethod", payload);
    }

    /**
     * 构造 create 建箱 update（id 固定 "fhdk"，与站点前端行为一致）。
     *
     * @return update 对象
     */
    private static JsonObject createUpdate() {
        JsonObject payload = new JsonObject();
        payload.addProperty("id", "fhdk");
        payload.addProperty("method", "create");
        payload.add("params", new JsonArray());
        return update("callMethod", payload);
    }

    /**
     * 构造 syncInput update。
     *
     * @param value 输入值
     * @return update 对象
     */
    private static JsonObject syncInput(String value) {
        JsonObject payload = new JsonObject();
        payload.addProperty("id", randomId());
        payload.addProperty("name", "user");
        payload.addProperty("value", value);
        return update("syncInput", payload);
    }

    /**
     * 调用 Livewire update 端点并返回解析后的响应。
     *
     * @param ctx     会话上下文（CSRF 与滚动 Cookie）
     * @param url     端点 URL
     * @param payload 请求体（fingerprint + serverMemo + updates）
     * @param label   渠道标识（错误信息用）
     * @return 响应 JSON 对象
     */
    private static JsonObject post(Ctx ctx, String url, JsonObject payload, String label) {
        // 必须用 JsonObject.toString()：Gson 的 Json.serialize 会丢弃 JsonNull 成员，
        // 导致 Livewire checksum 校验失败（memo 中 user/domain 等 null 字段必须保留）。
        HttpResult resp = HttpClient.post(url, payload.toString(),
                "application/json", postHeaders(ctx.csrf, ctx.cookies));
        // Laravel 每次响应都会滚动下发 session cookie，必须合并回上下文供后续请求携带
        ctx.cookies = ProviderUtil.mergeCookieStrings(ctx.cookies, ProviderUtil.extractAllCookies(resp));
        if (!resp.isOk()) {
            throw new RuntimeException("livewire2(" + label + "): HTTP " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        return Json.parseObject(resp.getBody());
    }

    /**
     * 用响应 serverMemo 滚动合并 data/htmlHash/checksum 到请求 memo。
     *
     * @param memo 请求侧 serverMemo（就地更新）
     * @param resp 响应 JSON
     */
    private static void mergeMemo(JsonObject memo, JsonObject resp) {
        JsonObject respMemo = resp != null && resp.has("serverMemo")
                ? resp.getAsJsonObject("serverMemo") : null;
        if (respMemo == null) {
            return;
        }
        JsonObject respData = respMemo.has("data") && respMemo.get("data").isJsonObject()
                ? respMemo.getAsJsonObject("data") : null;
        if (respData != null) {
            JsonObject data = memo.has("data") && memo.get("data").isJsonObject()
                    ? memo.getAsJsonObject("data") : new JsonObject();
            for (Map.Entry<String, JsonElement> entry : respData.entrySet()) {
                data.add(entry.getKey(), entry.getValue());
            }
            memo.add("data", data);
        }
        if (respMemo.has("checksum")) {
            memo.add("checksum", respMemo.get("checksum"));
        }
        if (respMemo.has("htmlHash")) {
            memo.add("htmlHash", respMemo.get("htmlHash"));
        }
    }

    /**
     * 通用建箱流程，域名取组件域名列表第一个。
     *
     * @param channel 渠道标识
     * @param base    站点根 URL
     * @return 邮箱信息（token 为会话凭据 JSON 串）
     */
    public static EmailInfo generate(String channel, String base) {
        String actions = base + "/livewire/message/frontend.actions";
        String app = base + "/livewire/message/frontend.app";
        String mailbox = base + "/mailbox/";

        // 站点/CDN 会间歇性下发缺字段（无 user/domain 等）的旧渲染变体，其 checksum 与
        // 完整 memo 不匹配会导致后续 POST 500，故检测到残缺 memo 时重取首页。
        Ctx ctx = new Ctx();
        JsonObject comp1 = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            String page = get(ctx, base, "", channel).getBody();
            ctx.csrf = findCsrf(page);
            comp1 = Json.parseObject(findComponent(page, "in_app: true", channel));
            if (comp1 != null && comp1.has("serverMemo") && comp1.get("serverMemo").isJsonObject()) {
                JsonObject data = comp1.getAsJsonObject("serverMemo").has("data")
                        && comp1.getAsJsonObject("serverMemo").get("data").isJsonObject()
                        ? comp1.getAsJsonObject("serverMemo").getAsJsonObject("data") : null;
                if (data != null && data.has("user") && data.has("domain")) {
                    break;
                }
            }
            comp1 = null;
        }
        if (comp1 == null) {
            throw new RuntimeException("livewire2(" + channel
                    + "): 首页组件 memo 残缺（缺少 user/domain 字段），多次重取未恢复");
        }
        JsonObject memo1 = comp1.getAsJsonObject("serverMemo").deepCopy();

        String domain = "";
        JsonObject memoData = memo1.has("data") ? memo1.getAsJsonObject("data") : null;
        if (memoData != null && memoData.has("domains") && memoData.get("domains").isJsonArray()) {
            JsonArray domains = memoData.getAsJsonArray("domains");
            if (domains.size() > 0 && domains.get(0).isJsonPrimitive()) {
                domain = domains.get(0).getAsString();
            }
        }
        if (domain.isEmpty()) {
            throw new RuntimeException("livewire2(" + channel + "): 无可用域名");
        }

        String local = randomLocal();
        JsonObject payload = new JsonObject();
        payload.add("fingerprint", comp1.get("fingerprint"));
        payload.add("serverMemo", memo1);
        JsonArray updates = new JsonArray();
        updates.add(syncInput(local));
        updates.add(callMethod("setDomain", domain));
        payload.add("updates", updates);

        mergeMemo(memo1, post(ctx, actions, payload, channel));

        JsonArray createUpdates = new JsonArray();
        createUpdates.add(createUpdate());
        payload.add("updates", createUpdates);
        JsonObject resp2 = post(ctx, actions, payload, channel);

        // 站点每日限额等错误通过 effects.dispatches 报告
        if (resp2 != null && resp2.has("effects") && resp2.get("effects").isJsonObject()) {
            JsonArray dispatches = resp2.getAsJsonObject("effects").has("dispatches")
                    && resp2.getAsJsonObject("effects").get("dispatches").isJsonArray()
                    ? resp2.getAsJsonObject("effects").getAsJsonArray("dispatches") : null;
            if (dispatches != null && dispatches.size() > 0
                    && dispatches.get(0).isJsonObject()) {
                JsonObject data = dispatches.get(0).getAsJsonObject().has("data")
                        && dispatches.get(0).getAsJsonObject().get("data").isJsonObject()
                        ? dispatches.get(0).getAsJsonObject().getAsJsonObject("data") : null;
                if (data != null && "error".equals(Json.str(data, "type"))) {
                    throw new RuntimeException("livewire2(" + channel + "): 创建失败: "
                            + Json.str(data, "message"));
                }
            }
        }
        mergeMemo(memo1, resp2);

        String email = local + "@" + domain;

        // 步骤4：mailbox 页组件2。必须在建箱之后请求：建箱前页面不含 frontend.app
        // （x-data 含 "id: 0"），只有未建箱变体。
        String mailboxPage = get(ctx, mailbox, base, channel).getBody();
        JsonObject comp2 = Json.parseObject(findComponent(mailboxPage, "id: 0", channel));
        if (comp2 == null) {
            throw new RuntimeException("livewire2(" + channel + "): 组件2解析失败");
        }
        JsonObject memo2 = comp2.getAsJsonObject("serverMemo").deepCopy();

        JsonObject payload2 = new JsonObject();
        payload2.add("fingerprint", comp2.get("fingerprint"));
        payload2.add("serverMemo", memo2);
        JsonArray syncUpdates = new JsonArray();
        syncUpdates.add(fireEvent("syncEmail", email));
        payload2.add("updates", syncUpdates);
        // 步骤5：响应 memo 不合并（与 Go 参考一致）
        post(ctx, actions, payload2, channel);

        JsonArray fetchUpdates = new JsonArray();
        fetchUpdates.add(fireEvent("syncEmail", email));
        fetchUpdates.add(fireEvent("fetchMessages"));
        payload2.add("updates", fetchUpdates);
        JsonObject resp5 = post(ctx, app, payload2, channel);

        JsonObject resp5Memo = resp5 != null && resp5.has("serverMemo")
                ? resp5.getAsJsonObject("serverMemo") : null;
        JsonObject resp5Data = resp5Memo != null && resp5Memo.has("data")
                && resp5Memo.get("data").isJsonObject() ? resp5Memo.getAsJsonObject("data") : null;
        if (resp5Data != null && resp5Data.has("error")) {
            throw new RuntimeException("livewire2(" + channel + "): 同步失败: "
                    + Json.str(resp5Data, "error"));
        }
        mergeMemo(memo2, resp5);

        JsonObject session = new JsonObject();
        session.add("fingerprint", comp2.get("fingerprint"));
        session.add("serverMemo", memo2);
        session.addProperty("csrf", ctx.csrf);
        session.addProperty("cookies", ctx.cookies);
        session.addProperty("actionsUrl", actions);
        session.addProperty("appUrl", app);
        // 同 post：token 也需保留 memo 中的 null 成员，避免收信时 checksum 校验失败
        return new EmailInfo(channel, email, session.toString(), null, null);
    }

    /**
     * 通用收信（fetchMessages 轮询，content 即 HTML 正文）。
     *
     * @param email 邮箱地址
     * @param token 会话凭据 JSON 串
     * @return 邮件列表
     */
    public static List<Email> getEmails(String email, String token) {
        String address = email != null ? email.trim() : "";
        if (address.isEmpty()) {
            throw new RuntimeException("livewire2: 邮箱地址为空");
        }
        if (token == null || token.trim().isEmpty()) {
            throw new RuntimeException("livewire2: token 缺失");
        }
        JsonObject session = Json.parseObject(token);
        if (session == null) {
            throw new RuntimeException("livewire2: token 解析失败");
        }
        String appUrl = Json.str(session, "appUrl");
        Ctx ctx = new Ctx();
        ctx.csrf = Json.str(session, "csrf");
        ctx.cookies = Json.str(session, "cookies");

        JsonObject payload = new JsonObject();
        payload.add("fingerprint", session.get("fingerprint"));
        payload.add("serverMemo", session.get("serverMemo"));
        JsonArray updates = new JsonArray();
        updates.add(fireEvent("fetchMessages"));
        payload.add("updates", updates);
        JsonObject resp = post(ctx, appUrl, payload, "livewire2");

        JsonObject respMemo = resp != null && resp.has("serverMemo")
                ? resp.getAsJsonObject("serverMemo") : null;
        if (respMemo == null) {
            throw new RuntimeException("livewire2: 收信响应缺少 serverMemo");
        }
        // Livewire 只回传变化的数据：无新邮件时 serverMemo 不含 data 键，视为空列表
        if (!respMemo.has("data") || !respMemo.get("data").isJsonObject()) {
            return new ArrayList<>();
        }
        JsonObject data = respMemo.getAsJsonObject("data");
        List<Email> result = new ArrayList<>();
        if (data.has("error")) {
            return result;
        }
        JsonArray rows = data.has("messages") && data.get("messages").isJsonArray()
                ? data.getAsJsonArray("messages") : null;
        if (rows == null) {
            return result;
        }
        for (JsonElement row : rows) {
            if (!row.isJsonObject()) {
                continue;
            }
            JsonObject item = row.getAsJsonObject();
            String content = Json.str(item, "content");
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", Json.str(item, "id"));
            flat.put("from", Json.str(item, "sender_email"));
            flat.put("to", address);
            flat.put("subject", Json.str(item, "subject"));
            flat.put("html", content);
            flat.put("date", Json.str(item, "date"));
            result.add(Normalizer.normalizeEmail(flat, address));
        }
        return result;
    }
}

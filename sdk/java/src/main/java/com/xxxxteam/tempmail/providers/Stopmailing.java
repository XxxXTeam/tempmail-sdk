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

/**
 * StopMailing 渠道 — https://stopmailing.net
 *
 * <p>匿名 POST /api/emails 创建地址（默认 10 分钟 TTL）；GET
 * /api/emails/{address}/messages 列摘要（已带 text body），再逐封 GET
 * /api/emails/{address}/messages/{id} 取 body + body_html。地址本身即读取凭据。</p>
 *
 * <p>服务端响应 JSON 的字符串值内存在未转义控制字符（裸换行），标准解析会失败，
 * 因此解析前先用 {@link #sanitizeJson} 在字符串字面量内部做控制字符转义。</p>
 */
public final class Stopmailing {

    private static final String API_BASE = "https://stopmailing.net/api";

    private Stopmailing() {
    }

    /**
     * 构造 stopmailing 请求通用头。
     *
     * @return 请求头
     */
    private static Map<String, String> headers() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        return headers;
    }

    /**
     * 净化服务端非法 JSON：仅在字符串字面量内部把裸 \n/\r/\t 转为转义序列，
     * 已转义序列（反斜杠后的字符）原样保留。
     *
     * @param raw 原始响应文本
     * @return 可被标准 JSON 解析器接受的文本
     */
    private static String sanitizeJson(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 16);
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                    out.append(c);
                    continue;
                }
                switch (c) {
                    case '\\':
                        escaped = true;
                        out.append(c);
                        break;
                    case '"':
                        inString = false;
                        out.append(c);
                        break;
                    case '\n':
                        out.append("\\n");
                        break;
                    case '\r':
                        out.append("\\r");
                        break;
                    case '\t':
                        out.append("\\t");
                        break;
                    default:
                        out.append(c);
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            }
            out.append(c);
        }
        return out.toString();
    }

    /**
     * 发送 GET 并返回净化后的 JSON 文本。
     *
     * @param path 相对路径
     * @return 净化后的 JSON 文本
     */
    private static String getJson(String path) {
        HttpResult resp = HttpClient.get(API_BASE + path, headers());
        if (!resp.isOk()) {
            throw new RuntimeException("stopmailing: HTTP " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        return sanitizeJson(resp.getBody());
    }

    /**
     * 匿名创建邮箱：地址本身即读取凭据。
     *
     * @param channel 渠道标识
     * @return 邮箱信息
     */
    public static EmailInfo generate(String channel) {
        HttpResult resp = HttpClient.post(API_BASE + "/emails", null, null, headers());
        if (!resp.isOk()) {
            throw new RuntimeException("stopmailing: 创建邮箱失败 http " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonObject root = Json.parseObject(sanitizeJson(resp.getBody()));
        JsonElement emailEl = root != null ? root.get("email") : null;
        String address = emailEl != null && emailEl.isJsonObject()
                ? Json.str(emailEl.getAsJsonObject(), "address").trim() : "";
        if (address.isEmpty()) {
            throw new RuntimeException("stopmailing: 无效的创建响应");
        }
        return new EmailInfo(channel, address);
    }

    /**
     * 获取邮件列表并逐封补全正文，单封详情失败时保留摘要。
     *
     * @param email 邮箱地址
     * @param token 地址即凭据，此处忽略
     * @return 邮件列表
     */
    public static List<Email> getEmails(String email, String token) {
        String address = email != null ? email.trim() : "";
        if (address.isEmpty()) {
            throw new RuntimeException("stopmailing: 邮箱地址为空");
        }
        JsonObject root = Json.parseObject(getJson("/emails/" + address + "/messages"));
        JsonArray rows = Json.arr(root, "messages");
        List<Email> result = new ArrayList<>();
        if (rows == null) {
            return result;
        }
        for (JsonElement row : rows) {
            if (!row.isJsonObject()) {
                continue;
            }
            JsonObject item = row.getAsJsonObject();
            String messageId = Json.str(item, "id").trim();
            String bodyText = Json.str(item, "body");
            String bodyHtml = "";
            if (!messageId.isEmpty()) {
                JsonObject detail = fetchDetail(address, messageId);
                if (detail != null) {
                    String detailText = Json.str(detail, "body");
                    if (!detailText.trim().isEmpty()) {
                        bodyText = detailText;
                    }
                    bodyHtml = Json.str(detail, "body_html");
                }
            }
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", messageId);
            flat.put("from", Json.str(item, "from"));
            flat.put("to", Json.str(item, "to"));
            flat.put("subject", Json.str(item, "subject"));
            flat.put("body", bodyText);
            flat.put("html", bodyHtml);
            flat.put("date", ProviderUtil.firstNonEmpty(
                    Json.str(item, "date"), Json.str(item, "received_at")));
            result.add(Normalizer.normalizeEmail(flat, address));
        }
        return result;
    }

    /**
     * 拉取单封详情（text + html 双版本），失败返回 null。
     *
     * @param address   邮箱地址
     * @param messageId 邮件 ID
     * @return 详情对象，失败返回 null
     */
    private static JsonObject fetchDetail(String address, String messageId) {
        try {
            return Json.parseObject(getJson("/emails/" + address + "/messages/" + messageId));
        } catch (RuntimeException e) {
            return null;
        }
    }
}

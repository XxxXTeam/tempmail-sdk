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
 * YelMail 渠道 — https://yelmail.com
 *
 * <p>匿名 POST /api/v1/inboxes（空 JSON body）返回
 * {@code data.inbox{id,address,expiresAt}} 与 {@code data.token}；
 * token 内部保存为 "inboxID|token" 组合。收信先 GET
 * /api/v1/inboxes/{id}/messages（X-Inbox-Token 头）取摘要，再逐封
 * GET /api/v1/messages/{id} 拉正文（含 text/html 与附件）。</p>
 */
public final class Yelmail {

    private static final String API_BASE = "https://yelmail.com/api/v1";

    private Yelmail() {
    }

    /**
     * 构造 yelmail 请求通用头（收件请求需带 X-Inbox-Token）。
     *
     * @param inboxToken 收件箱令牌，创建请求传 null
     * @return 请求头
     */
    private static Map<String, String> headers(String inboxToken) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        headers.put("Content-Type", "application/json");
        if (inboxToken != null && !inboxToken.isEmpty()) {
            headers.put("X-Inbox-Token", inboxToken);
        }
        return headers;
    }

    /**
     * 匿名创建收件箱，token 以 "inboxID|token" 形式保存。
     *
     * @param channel 渠道标识
     * @return 邮箱信息
     */
    public static EmailInfo generate(String channel) {
        HttpResult resp = HttpClient.post(API_BASE + "/inboxes", "{}",
                "application/json", headers(null));
        if (!resp.isOk()) {
            throw new RuntimeException("yelmail: 创建邮箱失败 http " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonObject root = Json.parseObject(resp.getBody());
        JsonElement dataEl = root != null ? root.get("data") : null;
        if (dataEl == null || !dataEl.isJsonObject()) {
            throw new RuntimeException("yelmail: 无效的创建响应");
        }
        JsonObject data = dataEl.getAsJsonObject();
        JsonElement inboxEl = data.get("inbox");
        JsonObject inbox = inboxEl != null && inboxEl.isJsonObject()
                ? inboxEl.getAsJsonObject() : null;
        String id = inbox == null ? "" : Json.str(inbox, "id").trim();
        String address = inbox == null ? "" : Json.str(inbox, "address").trim();
        String token = Json.str(data, "token").trim();
        if (id.isEmpty() || address.isEmpty() || token.isEmpty()) {
            throw new RuntimeException("yelmail: 无效的创建响应");
        }
        Long expiresMs = ProviderUtil.parseIsoMillis(
                inbox == null ? "" : Json.str(inbox, "expiresAt"));
        return new EmailInfo(channel, address, id + "|" + token, expiresMs, null);
    }

    /**
     * 读取摘要列表并逐封拉取正文，单封详情失败时跳过该封。
     *
     * @param email 邮箱地址
     * @param token "inboxID|token" 组合
     * @return 邮件列表
     */
    public static List<Email> getEmails(String email, String token) {
        String[] parts = (token != null ? token : "").split("\\|", 2);
        if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            throw new RuntimeException("yelmail: 无效的会话令牌");
        }
        String inboxId = parts[0];
        String inboxToken = parts[1];

        HttpResult resp = HttpClient.get(API_BASE + "/inboxes/"
                + ProviderUtil.urlEncode(inboxId) + "/messages", headers(inboxToken));
        if (!resp.isOk()) {
            throw new RuntimeException("yelmail: 读取收件箱失败 http " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonObject root = Json.parseObject(resp.getBody());
        JsonElement dataEl = root != null ? root.get("data") : null;
        JsonArray items = dataEl != null && dataEl.isJsonObject()
                ? Json.arr(dataEl.getAsJsonObject(), "items") : null;
        List<Email> result = new ArrayList<>();
        if (items == null) {
            return result;
        }
        for (JsonElement row : items) {
            if (!row.isJsonObject()) {
                continue;
            }
            String messageId = Json.str(row.getAsJsonObject(), "id").trim();
            if (messageId.isEmpty()) {
                continue;
            }
            Map<String, Object> flat = fetchDetail(inboxToken, messageId);
            if (flat == null) {
                continue;
            }
            result.add(Normalizer.normalizeEmail(flat, email));
        }
        return result;
    }

    /**
     * 拉取单封邮件正文并扁平化为归一化输入。
     *
     * @param inboxToken 收件箱令牌
     * @param messageId  邮件 ID
     * @return 扁平字段字典，失败返回 null
     */
    private static Map<String, Object> fetchDetail(String inboxToken, String messageId) {
        try {
            HttpResult resp = HttpClient.get(API_BASE + "/messages/"
                    + ProviderUtil.urlEncode(messageId), headers(inboxToken));
            if (!resp.isOk()) {
                return null;
            }
            JsonObject root = Json.parseObject(resp.getBody());
            JsonElement dataEl = root != null ? root.get("data") : null;
            if (dataEl == null || !dataEl.isJsonObject()) {
                return null;
            }
            JsonObject data = dataEl.getAsJsonObject();
            String id = Json.str(data, "id").trim();
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", id.isEmpty() ? messageId : id);
            JsonElement fromEl = data.get("from");
            flat.put("from", fromEl != null && fromEl.isJsonObject()
                    ? Json.str(fromEl.getAsJsonObject(), "address")
                    : Json.str(data, "from"));
            flat.put("subject", Json.str(data, "subject"));
            flat.put("text", Json.str(data, "text"));
            flat.put("html", Json.str(data, "html"));
            flat.put("received_at", Json.str(data, "receivedAt"));
            flat.put("attachments", Json.toRaw(data.get("attachments")));
            return flat;
        } catch (RuntimeException e) {
            return null;
        }
    }
}

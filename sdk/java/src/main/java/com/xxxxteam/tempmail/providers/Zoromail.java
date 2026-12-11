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
 * ZoroMail 渠道 — https://zoromail.com
 *
 * <p>会话式 JSON API：POST /api.php 携带 op 操作码，需带 Origin/Referer
 * 通过站点来源校验。op=generate 创建邮箱并返回 Bearer token；
 * op=inbox 列摘要，op=message 逐封取正文（含 text/html 与附件）；
 * 响应 ok 非 true 即视为失败。</p>
 */
public final class Zoromail {

    private static final String API_URL = "https://zoromail.com/api.php";

    private Zoromail() {
    }

    /**
     * 构造 zoromail 请求通用头（含站点来源校验头）。
     *
     * @param token Bearer 令牌，创建请求传 null
     * @return 请求头
     */
    private static Map<String, String> headers(String token) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        headers.put("Content-Type", "application/json");
        headers.put("Origin", "https://zoromail.com");
        headers.put("Referer", "https://zoromail.com/");
        if (token != null && !token.isEmpty()) {
            headers.put("Authorization", "Bearer " + token);
        }
        return headers;
    }

    /**
     * 调用 api.php 并校验 ok 字段。
     *
     * @param payload 操作载荷
     * @param token   Bearer 令牌，创建请求传 null
     * @return 响应对象
     */
    private static JsonObject call(Map<String, Object> payload, String token) {
        HttpResult resp = HttpClient.post(API_URL, Json.serialize(payload),
                "application/json", headers(token));
        if (!resp.isOk()) {
            throw new RuntimeException("zoromail: HTTP " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonObject out = Json.parseObject(resp.getBody());
        if (out == null) {
            throw new RuntimeException("zoromail: 解析响应失败");
        }
        JsonElement ok = out.get("ok");
        if (ok == null || !ok.isJsonPrimitive() || !ok.getAsJsonPrimitive().isBoolean()
                || !ok.getAsBoolean()) {
            throw new RuntimeException("zoromail: 服务返回失败");
        }
        return out;
    }

    /**
     * 创建邮箱，返回的 token 即后续读取凭据。
     *
     * @param channel 渠道标识
     * @return 邮箱信息
     */
    public static EmailInfo generate(String channel) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("op", "generate");
        JsonObject out = call(payload, null);
        String address = Json.str(out, "email").trim();
        String token = Json.str(out, "token").trim();
        if (address.isEmpty() || token.isEmpty()) {
            throw new RuntimeException("zoromail: 无效的创建响应");
        }
        Long expiresMs = ProviderUtil.parseIsoMillis(Json.str(out, "expires_at"));
        return new EmailInfo(channel, address, token, expiresMs, null);
    }

    /**
     * 读取邮件列表并逐封拉取正文，单封详情失败时跳过该封。
     *
     * @param email 邮箱地址
     * @param token 建箱返回的 Bearer 令牌
     * @return 邮件列表
     */
    public static List<Email> getEmails(String email, String token) {
        Map<String, Object> inboxPayload = new LinkedHashMap<>();
        inboxPayload.put("op", "inbox");
        JsonObject inbox = call(inboxPayload, token);
        JsonArray rows = Json.arr(inbox, "messages");
        List<Email> result = new ArrayList<>();
        if (rows == null) {
            return result;
        }
        for (JsonElement row : rows) {
            if (!row.isJsonObject()) {
                continue;
            }
            Long messageId = numericId(row.getAsJsonObject().get("id"));
            if (messageId == null) {
                continue;
            }
            JsonObject detail;
            try {
                Map<String, Object> messagePayload = new LinkedHashMap<>();
                messagePayload.put("op", "message");
                messagePayload.put("id", messageId);
                detail = call(messagePayload, token);
            } catch (RuntimeException e) {
                continue;
            }
            String id = Json.str(detail, "id").trim();
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", id.isEmpty() ? String.valueOf(messageId) : id);
            flat.put("from", Json.str(detail, "from"));
            flat.put("subject", Json.str(detail, "subject"));
            flat.put("text", Json.str(detail, "body_text"));
            flat.put("html", Json.str(detail, "body_html"));
            flat.put("received_at", Json.str(detail, "received_at"));
            flat.put("attachments", Json.toRaw(detail.get("attachments")));
            result.add(Normalizer.normalizeEmail(flat, email));
        }
        return result;
    }

    /**
     * 将 JSON 标量转为数值 ID（字符串形式亦接受）。
     *
     * @param node JSON 节点
     * @return 数值 ID，无法解析返回 null
     */
    private static Long numericId(JsonElement node) {
        if (node == null || !node.isJsonPrimitive()) {
            return null;
        }
        try {
            return Long.parseLong(Json.nodeToString(node).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

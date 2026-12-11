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
 * Agent Temp Mail 渠道 — https://agent-temp-mail.com
 *
 * <p>POST /v1/bootstrap（空 JSON body）返回 address 与 Ed25519 私钥
 * （PKCS8 base64url），私钥作为 Bearer 令牌调用 POST /v1/easy 工具接口：
 * list_messages 列摘要，get_message 取正文（仅纯文本）。</p>
 */
public final class AgentTempMail {

    private static final String BASE_URL = "https://agent-temp-mail.com";

    private AgentTempMail() {
    }

    /**
     * 构造 agent-temp-mail 请求通用头（工具接口需带 Bearer 认证）。
     *
     * @param token 私钥令牌，创建请求传 null
     * @return 请求头
     */
    private static Map<String, String> headers(String token) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        headers.put("Content-Type", "application/json");
        if (token != null && !token.isEmpty()) {
            headers.put("Authorization", "Bearer " + token);
        }
        return headers;
    }

    /**
     * 创建密钥派生地址，私钥即读取凭据。
     *
     * @param channel 渠道标识
     * @return 邮箱信息
     */
    public static EmailInfo generate(String channel) {
        HttpResult resp = HttpClient.post(BASE_URL + "/v1/bootstrap", "{}",
                "application/json", headers(null));
        if (!resp.isOk()) {
            throw new RuntimeException("agent-temp-mail: 创建邮箱失败 http " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonObject data = Json.parseObject(resp.getBody());
        String address = data == null ? "" : Json.str(data, "address").trim();
        String key = data == null ? "" : Json.str(data, "private_key_pkcs8").trim();
        if (address.isEmpty() || key.isEmpty()) {
            throw new RuntimeException("agent-temp-mail: 无效的创建响应");
        }
        return new EmailInfo(channel, address, key, null, null);
    }

    /**
     * 列出消息并逐封读取正文，单封详情失败时跳过该封。
     *
     * @param email 邮箱地址
     * @param token 建箱返回的私钥令牌
     * @return 邮件列表
     */
    public static List<Email> getEmails(String email, String token) {
        JsonObject page = easyCall(token, "list_messages", new JsonObject());
        JsonArray messages = Json.arr(page, "messages");
        List<Email> result = new ArrayList<>();
        if (messages == null) {
            return result;
        }
        for (JsonElement row : messages) {
            if (!row.isJsonObject()) {
                continue;
            }
            String messageId = Json.str(row.getAsJsonObject(), "id").trim();
            if (messageId.isEmpty()) {
                continue;
            }
            JsonObject raw;
            try {
                JsonObject arguments = new JsonObject();
                arguments.addProperty("message_id", messageId);
                raw = easyCall(token, "get_message", arguments);
            } catch (RuntimeException e) {
                continue;
            }
            String id = Json.str(raw, "id").trim();
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", id.isEmpty() ? messageId : id);
            flat.put("from", Json.str(raw, "sender"));
            flat.put("subject", Json.str(raw, "subject"));
            flat.put("text", Json.str(raw, "text"));
            flat.put("received_at", Json.str(raw, "received_at"));
            result.add(Normalizer.normalizeEmail(flat, email));
        }
        return result;
    }

    /**
     * 调用 /v1/easy 工具接口并返回 result 对象。
     *
     * @param token     私钥令牌
     * @param tool      工具名
     * @param arguments 工具参数
     * @return result 对象
     */
    private static JsonObject easyCall(String token, String tool, JsonObject arguments) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tool", tool);
        payload.put("arguments", Json.toRaw(arguments));
        HttpResult resp = HttpClient.post(BASE_URL + "/v1/easy", Json.serialize(payload),
                "application/json", headers(token));
        if (!resp.isOk()) {
            throw new RuntimeException("agent-temp-mail: HTTP " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonObject root = Json.parseObject(resp.getBody());
        JsonElement resultEl = root != null ? root.get("result") : null;
        if (resultEl == null || !resultEl.isJsonObject()) {
            throw new RuntimeException("agent-temp-mail: 无效的响应");
        }
        return resultEl.getAsJsonObject();
    }
}

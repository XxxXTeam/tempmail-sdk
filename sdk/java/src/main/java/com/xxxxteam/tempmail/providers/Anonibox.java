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
 * Anonibox 渠道 — https://anonibox.com
 *
 * <p>纯 REST，免 key，Bearer token 认证，24h TTL：POST /api/inbox（空 JSON body）
 * 创建地址并返回 Bearer token；GET /api/inbox/{address}/messages 列摘要（含 otp）；
 * GET /api/inbox/{address}/messages/{id} 详情，提供净化后的完整 text + html。
 * 读取凭据为创建时返回的 token。</p>
 *
 * <p>坑：anonibox.com 对所有请求 307 重定向到 www.anonibox.com，跟随跨子域重定向
 * 会丢弃 Authorization 头导致 401，因此直接请求 www 主机；地址进入路径段必须
 * URL 编码（@ → %40）。</p>
 */
public final class Anonibox {

    private static final String API_BASE = "https://www.anonibox.com/api";

    private Anonibox() {
    }

    /**
     * 构造 anonibox 请求通用头。
     *
     * @param token Bearer token，可为空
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
     * 统一请求并返回响应体，非 2xx 抛错（401 = token 无效，404 = 邮箱过期）。
     *
     * @param method HTTP 方法
     * @param path   API 路径
     * @param body   请求体，可为 null
     * @param token  Bearer token，可为空
     * @return 响应体
     */
    private static String request(String method, String path, String body, String token) {
        HttpResult resp = "POST".equals(method)
                ? HttpClient.post(API_BASE + path, body, "application/json", headers(token))
                : HttpClient.get(API_BASE + path, headers(token));
        if (!resp.isOk()) {
            throw new RuntimeException("anonibox: HTTP " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        return resp.getBody();
    }

    /**
     * 匿名创建 anonibox 邮箱（24h TTL）。
     *
     * @param channel 渠道标识
     * @return 邮箱信息（token 为创建时返回的 Bearer token）
     */
    public static EmailInfo generate(String channel) {
        String body = request("POST", "/inbox", "{}", "");
        JsonObject root = Json.parseObject(body);
        String address = root != null ? Json.str(root, "address").trim() : "";
        String token = root != null ? Json.str(root, "token").trim() : "";
        if (address.isEmpty() || token.isEmpty()) {
            throw new RuntimeException("anonibox: 创建响应缺少 address 或 token");
        }
        return new EmailInfo(channel, address, token, null, null);
    }

    /**
     * 获取邮件列表并逐封拉取完整正文（text + html），单封详情失败时保留摘要。
     *
     * @param email 邮箱地址
     * @param token 创建时返回的 Bearer token
     * @return 邮件列表
     */
    public static List<Email> getEmails(String email, String token) {
        String address = email != null ? email.trim() : "";
        if (address.isEmpty()) {
            throw new RuntimeException("anonibox: 邮箱地址为空");
        }
        if (token == null || token.trim().isEmpty()) {
            throw new RuntimeException("anonibox: token 缺失");
        }
        String enc = ProviderUtil.urlEncode(address);
        JsonArray rows = Json.arr(Json.parseObject(
                request("GET", "/inbox/" + enc + "/messages", null, token)), "messages");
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
            String textBody = "";
            String htmlBody = "";
            if (!messageId.isEmpty()) {
                JsonObject detail = fetchDetail(enc, messageId, token);
                if (detail != null) {
                    textBody = Json.str(detail, "text");
                    htmlBody = Json.str(detail, "html");
                }
            }
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", messageId);
            flat.put("from", Json.str(item, "from"));
            flat.put("to", address);
            flat.put("subject", Json.str(item, "subject"));
            flat.put("text", textBody);
            flat.put("html", htmlBody);
            flat.put("date", Json.str(item, "receivedAt"));
            result.add(Normalizer.normalizeEmail(flat, address));
        }
        return result;
    }

    /**
     * 拉取单封详情（净化后的 text + html），失败返回 null。
     *
     * @param enc       URL 编码后的收件地址
     * @param messageId 邮件 ID
     * @param token     Bearer token
     * @return 详情对象，失败返回 null
     */
    private static JsonObject fetchDetail(String enc, String messageId, String token) {
        try {
            JsonObject root = Json.parseObject(
                    request("GET", "/inbox/" + enc + "/messages/" + messageId, null, token));
            return root != null ? root : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}

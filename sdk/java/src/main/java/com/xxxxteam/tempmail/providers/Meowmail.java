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
 * MeowMail 渠道 — https://meowmail.in
 *
 * <p>匿名 POST /api/v1/inboxes（空 JSON body）创建地址，默认域名 catpost.site、
 * TTL 1 小时；GET /api/v1/inboxes/{address}/emails 列摘要，逐封 GET
 * /api/v1/emails/{id} 取 text_body + html_body。读取端点免密钥，地址本身即凭据。</p>
 */
public final class Meowmail {

    private static final String API_BASE = "https://api.meowmail.in/api/v1";

    private Meowmail() {
    }

    /**
     * 构造 meowmail 请求通用头。
     *
     * @return 请求头
     */
    private static Map<String, String> headers() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        headers.put("Content-Type", "application/json");
        return headers;
    }

    /**
     * 匿名创建邮箱（默认随机域名）。
     *
     * @param channel 渠道标识
     * @return 邮箱信息
     */
    public static EmailInfo generate(String channel) {
        HttpResult resp = HttpClient.post(API_BASE + "/inboxes", "{}",
                "application/json", headers());
        if (!resp.isOk()) {
            throw new RuntimeException("meowmail: 创建邮箱失败 http " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonObject root = Json.parseObject(resp.getBody());
        JsonElement dataEl = root != null ? root.get("data") : null;
        String address = dataEl != null && dataEl.isJsonObject()
                ? Json.str(dataEl.getAsJsonObject(), "address").trim() : "";
        if (address.isEmpty()) {
            throw new RuntimeException("meowmail: 无效的创建响应");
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
            throw new RuntimeException("meowmail: 邮箱地址为空");
        }
        HttpResult resp = HttpClient.get(API_BASE + "/inboxes/" + address + "/emails", headers());
        if (!resp.isOk()) {
            throw new RuntimeException("meowmail: 获取邮件列表失败 http " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonArray rows = Json.arr(Json.parseObject(resp.getBody()), "data");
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
                JsonObject detail = fetchDetail(messageId);
                if (detail != null) {
                    textBody = Json.str(detail, "text_body");
                    htmlBody = Json.str(detail, "html_body");
                }
            }
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", messageId);
            flat.put("from", Json.str(item, "sender"));
            flat.put("to", ProviderUtil.firstNonEmpty(Json.str(item, "address"), address));
            flat.put("subject", Json.str(item, "subject"));
            flat.put("body", textBody);
            flat.put("html", htmlBody);
            flat.put("date", Json.str(item, "received_at"));
            result.add(Normalizer.normalizeEmail(flat, address));
        }
        return result;
    }

    /**
     * 拉取单封详情（text_body + html_body），失败返回 null。
     *
     * @param messageId 邮件 ID
     * @return 详情对象，失败返回 null
     */
    private static JsonObject fetchDetail(String messageId) {
        try {
            HttpResult resp = HttpClient.get(API_BASE + "/emails/" + messageId, headers());
            if (!resp.isOk()) {
                return null;
            }
            JsonObject root = Json.parseObject(resp.getBody());
            JsonElement dataEl = root != null ? root.get("data") : null;
            return dataEl != null && dataEl.isJsonObject() ? dataEl.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}

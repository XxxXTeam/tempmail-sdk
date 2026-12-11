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
 * TempMail.now 渠道 — https://tempmail.now
 *
 * <p>站点无正式 API：GET /api/temp_email?duration=30 创建会话并在
 * Set-Cookie 下发会话 Cookie，后续 GET /fetch_emails 凭 Cookie 读取整个收件箱
 * （正文为 HTML，列表直接返回）。token 内部保存完整 Cookie 请求头
 * （"name=value; name2=value2"）。本 SDK 的 {@link HttpClient} 未配置
 * Cookie 容器（无全局会话），Cookie 仅通过本渠道显式请求头传递，互不串扰。</p>
 */
public final class TempmailNow {

    private static final String BASE_URL = "https://tempmail.now";

    private TempmailNow() {
    }

    /**
     * 构造 tempmail.now 请求通用头（读信需显式携带 Cookie）。
     *
     * @param cookie Cookie 请求头值，创建请求传 null
     * @return 请求头
     */
    private static Map<String, String> headers(String cookie) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        if (cookie != null && !cookie.isEmpty()) {
            headers.put("Cookie", cookie);
        }
        return headers;
    }

    /**
     * 创建 30 分钟会话并保存 Cookie。
     *
     * @param channel 渠道标识
     * @return 邮箱信息
     */
    public static EmailInfo generate(String channel) {
        HttpResult resp = HttpClient.get(BASE_URL + "/api/temp_email?duration=30", headers(null));
        if (!resp.isOk()) {
            throw new RuntimeException("tempmail.now: 创建邮箱失败 http " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonObject data = Json.parseObject(resp.getBody());
        String address = data == null ? "" : Json.str(data, "email").trim();
        String cookie = ProviderUtil.extractAllCookies(resp);
        if (address.isEmpty() || cookie.isEmpty()) {
            throw new RuntimeException("tempmail.now: 无效的创建响应");
        }
        return new EmailInfo(channel, address, cookie, null, null);
    }

    /**
     * 凭 Cookie 读取收件箱（body 为 HTML，交由归一化层归位）。
     *
     * @param email 邮箱地址
     * @param token 完整 Cookie 请求头值
     * @return 邮件列表
     */
    public static List<Email> getEmails(String email, String token) {
        HttpResult resp = HttpClient.get(BASE_URL + "/fetch_emails", headers(token));
        if (!resp.isOk()) {
            throw new RuntimeException("tempmail.now: 读取收件箱失败 http " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonArray rows = Json.arr(Json.parseObject(resp.getBody()), "emails");
        List<Email> result = new ArrayList<>();
        if (rows == null) {
            return result;
        }
        for (JsonElement row : rows) {
            if (!row.isJsonObject()) {
                continue;
            }
            JsonObject item = row.getAsJsonObject();
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", Json.str(item, "id"));
            flat.put("from", Json.str(item, "from_address"));
            flat.put("subject", Json.str(item, "subject"));
            flat.put("body", Json.str(item, "body"));
            flat.put("received_at", Json.str(item, "received_at"));
            flat.put("attachments", Json.toRaw(item.get("attachments")));
            result.add(Normalizer.normalizeEmail(flat, email));
        }
        return result;
    }
}

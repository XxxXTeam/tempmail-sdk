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
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * imail 渠道 — https://imail.us.cc
 *
 * <p>POST /v1/inbox（可带 domain）匿名创建并返回 address 与 access_token；
 * 读取时以 ?token= 鉴权，消息列表带 full=1 直接返回 text/html 正文。
 * 服务支持 imail.us.cc / rerouter.online / agpm.eu.cc / indev.eu.cc 域名。</p>
 */
public final class ImailUsCc {

    private static final String BASE_URL = "https://imail.us.cc/v1";

    /** 服务公开域名池。 */
    private static final Set<String> SUPPORTED_DOMAINS = Set.of(
            "imail.us.cc", "rerouter.online", "agpm.eu.cc", "indev.eu.cc");

    private ImailUsCc() {
    }

    /**
     * 判断域名是否在服务公开域名池内（大小写与首尾空白不敏感）。
     *
     * @param domain 域名
     * @return 支持返回 true
     */
    public static boolean isDomainSupported(String domain) {
        return domain != null && SUPPORTED_DOMAINS.contains(domain.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 构造 imail 请求通用头。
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
     * 创建邮箱，可选在服务支持的指定域名上生成。
     *
     * @param channel 渠道标识
     * @param domain  指定域名，可为 null
     * @return 邮箱信息
     */
    public static EmailInfo generate(String channel, String domain) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (domain != null && !domain.isBlank()) {
            payload.put("domain", domain.trim());
        }
        HttpResult resp = HttpClient.post(BASE_URL + "/inbox", Json.serialize(payload),
                "application/json", headers());
        if (!resp.isOk()) {
            throw new RuntimeException("imail: 创建邮箱失败 http " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonObject data = Json.parseObject(resp.getBody());
        String address = data == null ? "" : Json.str(data, "address").trim();
        String token = data == null ? "" : Json.str(data, "access_token").trim();
        if (address.isEmpty() || token.isEmpty()) {
            throw new RuntimeException("imail: 无效的创建响应");
        }
        return new EmailInfo(channel, address, token, null, null);
    }

    /**
     * 以 full=1 读取邮件列表（列表已含正文）。
     *
     * @param email 邮箱地址
     * @param token 建箱返回的 access_token
     * @return 邮件列表
     */
    public static List<Email> getEmails(String email, String token) {
        String endpoint = BASE_URL + "/inbox/" + ProviderUtil.urlEncode(email)
                + "/messages?full=1&token=" + ProviderUtil.urlEncode(token);
        HttpResult resp = HttpClient.get(endpoint, headers());
        if (!resp.isOk()) {
            throw new RuntimeException("imail messages: HTTP " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonArray rows = Json.arr(Json.parseObject(resp.getBody()), "messages");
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
            flat.put("from", ProviderUtil.firstNonEmpty(
                    Json.str(item, "from"), Json.str(item, "from_name")));
            flat.put("subject", Json.str(item, "subject"));
            flat.put("text", Json.str(item, "text"));
            flat.put("html", Json.str(item, "html"));
            flat.put("received_at", Json.str(item, "received_at"));
            flat.put("attachments", Json.toRaw(item.get("attachments")));
            result.add(Normalizer.normalizeEmail(flat, email));
        }
        return result;
    }
}

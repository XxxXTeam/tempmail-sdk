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
 * TempMail.ai 渠道 — https://www.tempmail.ai
 *
 * <p>匿名 POST /api/v1/accounts（空 JSON body）创建邮箱与密码，
 * POST /api/v1/token 换取 Bearer 令牌；GET /api/v1/messages 列摘要，
 * GET /api/v1/messages/{id} 逐封取正文（含 text/html 与附件）。</p>
 */
public final class TempmailAi {

    private static final String BASE_URL = "https://www.tempmail.ai/api/v1";

    private TempmailAi() {
    }

    /**
     * 构造 tempmail.ai 请求通用头（读信接口需带 Bearer 认证）。
     *
     * @param token Bearer 令牌，创建请求传 null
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
     * 创建邮箱并换取读取令牌。
     *
     * @param channel 渠道标识
     * @return 邮箱信息
     */
    public static EmailInfo generate(String channel) {
        HttpResult create = HttpClient.post(BASE_URL + "/accounts", "{}",
                "application/json", headers(null));
        if (!create.isOk()) {
            throw new RuntimeException("tempmail.ai: 创建邮箱失败 http " + create.getStatusCode()
                    + ": " + create.getBody().trim());
        }
        JsonObject account = Json.parseObject(create.getBody());
        String address = account == null ? "" : Json.str(account, "address").trim();
        String password = account == null ? "" : Json.str(account, "password").trim();
        if (address.isEmpty() || password.isEmpty()) {
            throw new RuntimeException("tempmail.ai: 无效的创建响应");
        }

        Map<String, Object> tokenBody = new LinkedHashMap<>();
        tokenBody.put("address", address);
        tokenBody.put("password", password);
        HttpResult tokenResp = HttpClient.post(BASE_URL + "/token", Json.serialize(tokenBody),
                "application/json", headers(null));
        if (!tokenResp.isOk()) {
            throw new RuntimeException("tempmail.ai: 换取令牌失败 http " + tokenResp.getStatusCode()
                    + ": " + tokenResp.getBody().trim());
        }
        JsonObject tokenData = Json.parseObject(tokenResp.getBody());
        String token = tokenData == null ? "" : Json.str(tokenData, "token").trim();
        if (token.isEmpty()) {
            throw new RuntimeException("tempmail.ai: 未获取到令牌");
        }
        Long expiresMs = ProviderUtil.parseIsoMillis(Json.str(account, "expires_at"));
        return new EmailInfo(channel, address, token, expiresMs, null);
    }

    /**
     * 读取邮件列表并逐封拉取正文，单封详情失败时跳过该封。
     *
     * @param email 邮箱地址
     * @param token 建箱换取到的 Bearer 令牌
     * @return 邮件列表
     */
    public static List<Email> getEmails(String email, String token) {
        HttpResult resp = HttpClient.get(BASE_URL + "/messages", headers(token));
        if (!resp.isOk()) {
            throw new RuntimeException("tempmail.ai: 获取邮件列表失败 http " + resp.getStatusCode()
                    + ": " + resp.getBody().trim());
        }
        JsonArray items = Json.arr(Json.parseObject(resp.getBody()), "items");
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
            JsonObject raw;
            try {
                raw = fetchDetail(token, messageId);
            } catch (RuntimeException e) {
                continue;
            }
            if (raw == null) {
                continue;
            }
            String id = Json.str(raw, "id").trim();
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", id.isEmpty() ? messageId : id);
            flat.put("from", Json.str(raw, "from"));
            flat.put("subject", Json.str(raw, "subject"));
            flat.put("text", Json.str(raw, "text"));
            flat.put("html", Json.str(raw, "html"));
            flat.put("created_at", Json.str(raw, "created_at"));
            flat.put("attachments", Json.toRaw(raw.get("attachments")));
            result.add(Normalizer.normalizeEmail(flat, email));
        }
        return result;
    }

    /**
     * 拉取单封邮件正文。
     *
     * @param token     Bearer 令牌
     * @param messageId 邮件 ID
     * @return 邮件对象，失败返回 null
     */
    private static JsonObject fetchDetail(String token, String messageId) {
        HttpResult resp = HttpClient.get(BASE_URL + "/messages/"
                + ProviderUtil.urlEncode(messageId), headers(token));
        if (!resp.isOk()) {
            return null;
        }
        return Json.parseObject(resp.getBody());
    }
}

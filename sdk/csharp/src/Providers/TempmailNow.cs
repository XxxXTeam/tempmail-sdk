using System;
using System.Collections.Generic;
using System.Text.Json.Nodes;

namespace XxxXTeam.TempMail.Providers;

/// <summary>
/// TempMail.now — https://tempmail.now
/// 站点无正式 API：GET /api/temp_email?duration=30 创建会话并下发 Cookie，
/// 后续 GET /fetch_emails 凭 Cookie 读取整个收件箱（正文为 HTML，列表直接返回）。
/// Cookie 值即读取凭据；使用禁用 Cookie 容器的裸客户端避免与其他渠道会话串扰。
/// </summary>
public static class TempmailNow
{
    private const string BaseUrl = "https://tempmail.now";

    private static Dictionary<string, string> AcceptHeaders() => new()
    {
        ["Accept"] = "application/json",
    };

    /// <summary>创建 30 分钟会话并保存完整 Cookie 头</summary>
    public static EmailInfo Generate(string channel)
    {
        var resp = Http.RawGet($"{BaseUrl}/api/temp_email?duration=30", AcceptHeaders());
        resp.EnsureSuccess();
        var data = Json.Parse(resp.Body) as JsonObject;
        var email = data is null ? "" : Json.Str(data, "email").Trim();
        var cookie = ProviderHttpUtil.CookieHeaderFrom(resp);
        if (email.Length == 0 || cookie.Length == 0)
            throw new Exception("tempmail.now: 无效的创建响应");
        return new EmailInfo(channel, email, cookie);
    }

    /// <summary>凭 Cookie 读取收件箱</summary>
    public static List<Email> GetEmails(string email, string? token)
    {
        var headers = AcceptHeaders();
        headers["Cookie"] = token ?? "";
        var resp = Http.RawGet($"{BaseUrl}/fetch_emails", headers);
        resp.EnsureSuccess();
        var emails = (Json.Parse(resp.Body) as JsonObject)?["emails"] as JsonArray;
        var result = new List<Email>();
        if (emails is null) return result;

        foreach (var item in emails)
        {
            if (item is not JsonObject io) continue;
            var flat = new Dictionary<string, object?>
            {
                ["id"] = Json.Str(io, "id"),
                ["from"] = Json.Str(io, "from_address"),
                ["subject"] = Json.Str(io, "subject"),
                ["body"] = Json.Str(io, "body"),
                ["received_at"] = Json.Str(io, "received_at"),
                ["attachments"] = Json.ToRaw(io["attachments"]),
            };
            result.Add(Normalize.NormalizeEmail(flat, email));
        }
        return result;
    }
}

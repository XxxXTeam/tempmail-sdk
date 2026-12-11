using System;
using System.Collections.Generic;
using System.Text.Json.Nodes;

namespace XxxXTeam.TempMail.Providers;

/// <summary>
/// TempMail.ai — https://www.tempmail.ai
/// 匿名 POST /accounts 创建邮箱与密码，POST /token 换取 Bearer 令牌，
/// GET /messages 列摘要、GET /messages/{id} 取正文（含 text/html 与附件）。
/// </summary>
public static class TempmailAi
{
    private const string ApiBase = "https://www.tempmail.ai/api/v1";

    private static Dictionary<string, string> Headers() => new()
    {
        ["Accept"] = "application/json",
        ["Content-Type"] = "application/json",
    };

    private static Dictionary<string, string> AuthHeaders(string token) => new()
    {
        ["Accept"] = "application/json",
        ["Authorization"] = $"Bearer {token}",
    };

    /// <summary>创建邮箱并换取读取令牌</summary>
    public static EmailInfo Generate(string channel)
    {
        var createResp = Http.Post($"{ApiBase}/accounts", "{}", "application/json", Headers());
        createResp.EnsureSuccess();
        var account = Json.Parse(createResp.Body) as JsonObject;
        var address = account is null ? "" : Json.Str(account, "address").Trim();
        var password = account is null ? "" : Json.Str(account, "password").Trim();
        if (address.Length == 0 || password.Length == 0)
            throw new Exception("tempmail.ai: 无效的创建响应");

        var payload = Json.Serialize(new Dictionary<string, object?>
        {
            ["address"] = address,
            ["password"] = password,
        });
        var tokenResp = Http.Post($"{ApiBase}/token", payload, "application/json", Headers());
        tokenResp.EnsureSuccess();
        var token = Json.Str(Json.Parse(tokenResp.Body), "token").Trim();
        if (token.Length == 0) throw new Exception("tempmail.ai: 未获取到令牌");

        long? expiresAt = null;
        var expires = account is null ? "" : Json.Str(account, "expires_at");
        if (expires.Length > 0 && DateTimeOffset.TryParse(expires.Replace("Z", "+00:00"), out var dto))
            expiresAt = dto.ToUnixTimeMilliseconds();
        return new EmailInfo(channel, address, token, expiresAt);
    }

    /// <summary>拉取单封邮件正文</summary>
    private static JsonObject? MessageDetail(string token, string messageId)
    {
        var resp = Http.Get($"{ApiBase}/messages/{Uri.EscapeDataString(messageId)}", AuthHeaders(token));
        resp.EnsureSuccess();
        return Json.Parse(resp.Body) as JsonObject;
    }

    /// <summary>读取邮件列表并逐封拉取正文</summary>
    public static List<Email> GetEmails(string email, string? token)
    {
        var listResp = Http.Get($"{ApiBase}/messages", AuthHeaders(token ?? ""));
        listResp.EnsureSuccess();
        var items = (Json.Parse(listResp.Body) as JsonObject)?["items"] as JsonArray;
        var result = new List<Email>();
        if (items is null) return result;

        foreach (var item in items)
        {
            if (item is not JsonObject io) continue;
            var messageId = Json.Str(io, "id").Trim();
            if (messageId.Length == 0) continue;

            JsonObject? detail;
            try { detail = MessageDetail(token ?? "", messageId); }
            catch { continue; }
            if (detail is null) continue;

            var detailId = Json.Str(detail, "id");
            var flat = new Dictionary<string, object?>
            {
                ["id"] = detailId.Length > 0 ? detailId : messageId,
                ["from"] = Json.Str(detail, "from"),
                ["subject"] = Json.Str(detail, "subject"),
                ["text"] = Json.Str(detail, "text"),
                ["html"] = Json.Str(detail, "html"),
                ["created_at"] = Json.Str(detail, "created_at"),
                ["attachments"] = Json.ToRaw(detail["attachments"]),
            };
            result.Add(Normalize.NormalizeEmail(flat, email));
        }
        return result;
    }
}

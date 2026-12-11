using System;
using System.Collections.Generic;
using System.Globalization;
using System.Text.Json.Nodes;

namespace XxxXTeam.TempMail.Providers;

/// <summary>
/// ZoroMail — https://zoromail.com
/// 会话式 JSON API：POST api.php 携带 op 操作码，创建返回 Bearer 令牌，
/// 读列表用 op=inbox，读正文用 op=message；需带 Origin/Referer 通过站点来源校验。
/// </summary>
public static class ZoroMail
{
    private const string ApiUrl = "https://zoromail.com/api.php";

    private static Dictionary<string, string> Headers(string token)
    {
        var headers = new Dictionary<string, string>
        {
            ["Accept"] = "application/json",
            ["Content-Type"] = "application/json",
            ["Origin"] = "https://zoromail.com",
            ["Referer"] = "https://zoromail.com/",
        };
        if (token.Length > 0) headers["Authorization"] = $"Bearer {token}";
        return headers;
    }

    /// <summary>调用 api.php 并校验 ok 标志</summary>
    private static JsonObject Call(JsonObject payload, string token)
    {
        var resp = Http.Post(ApiUrl, payload.ToJsonString(), "application/json", Headers(token));
        resp.EnsureSuccess();
        var data = Json.Parse(resp.Body) as JsonObject;
        if (data is null || Json.Str(data, "ok") != "true")
            throw new Exception("zoromail: 服务返回失败");
        return data;
    }

    /// <summary>创建邮箱，返回的 token 即后续读取凭据</summary>
    public static EmailInfo Generate(string channel)
    {
        var data = Call(new JsonObject { ["op"] = "generate" }, "");
        var email = Json.Str(data, "email").Trim();
        var token = Json.Str(data, "token").Trim();
        if (email.Length == 0 || token.Length == 0)
            throw new Exception("zoromail: 无效的创建响应");

        long? expiresAt = null;
        var expires = Json.Str(data, "expires_at");
        if (expires.Length > 0 && DateTimeOffset.TryParse(expires.Replace("Z", "+00:00"), out var dto))
            expiresAt = dto.ToUnixTimeMilliseconds();
        return new EmailInfo(channel, email, token, expiresAt);
    }

    /// <summary>读取邮件列表并逐封拉取正文</summary>
    public static List<Email> GetEmails(string email, string? token)
    {
        var inbox = Call(new JsonObject { ["op"] = "inbox" }, token ?? "");
        var rows = inbox["messages"] as JsonArray;
        var result = new List<Email>();
        if (rows is null) return result;

        foreach (var row in rows)
        {
            if (row is not JsonObject io) continue;
            var idNode = io["id"];
            if (idNode is null) continue;
            if (!double.TryParse(Json.NodeToString(idNode), NumberStyles.Any,
                    CultureInfo.InvariantCulture, out var idValue))
                continue;
            var messageId = (long)idValue;

            JsonObject detail;
            try
            {
                detail = Call(new JsonObject { ["op"] = "message", ["id"] = messageId }, token ?? "");
            }
            catch { continue; }

            var detailId = Json.Str(detail, "id");
            var flat = new Dictionary<string, object?>
            {
                ["id"] = detailId.Length > 0 ? detailId : messageId.ToString(CultureInfo.InvariantCulture),
                ["from"] = Json.Str(detail, "from"),
                ["subject"] = Json.Str(detail, "subject"),
                ["text"] = Json.Str(detail, "body_text"),
                ["html"] = Json.Str(detail, "body_html"),
                ["received_at"] = Json.Str(detail, "received_at"),
                ["attachments"] = Json.ToRaw(detail["attachments"]),
            };
            result.Add(Normalize.NormalizeEmail(flat, email));
        }
        return result;
    }
}

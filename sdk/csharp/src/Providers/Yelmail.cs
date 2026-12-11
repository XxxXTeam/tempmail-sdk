using System;
using System.Collections.Generic;
using System.Text.Json.Nodes;

namespace XxxXTeam.TempMail.Providers;

/// <summary>
/// YelMail — https://yelmail.com
/// 匿名 POST /inboxes 即得地址与一次性 token，token 通过 X-Inbox-Token 头读取该收件箱；
/// 列表只返回摘要，正文需逐封 GET /messages/{id}。
/// </summary>
public static class Yelmail
{
    private const string ApiBase = "https://yelmail.com/api/v1";

    private static Dictionary<string, string> Headers() => new()
    {
        ["Accept"] = "application/json",
        ["Content-Type"] = "application/json",
    };

    private static Dictionary<string, string> InboxHeaders(string inboxToken) => new()
    {
        ["Accept"] = "application/json",
        ["X-Inbox-Token"] = inboxToken,
    };

    /// <summary>匿名创建收件箱，token 以 "inboxID|token" 形式保存</summary>
    public static EmailInfo Generate(string channel)
    {
        var resp = Http.Post($"{ApiBase}/inboxes", "{}", "application/json", Headers());
        resp.EnsureSuccess();
        var data = (Json.Parse(resp.Body) as JsonObject)?["data"] as JsonObject;
        var inbox = data?["inbox"] as JsonObject;
        var address = inbox is null ? "" : Json.Str(inbox, "address").Trim();
        var inboxId = inbox is null ? "" : Json.Str(inbox, "id").Trim();
        var token = data is null ? "" : Json.Str(data, "token").Trim();
        if (address.Length == 0 || inboxId.Length == 0 || token.Length == 0)
            throw new Exception("yelmail: 无效的创建响应");

        long? expiresAt = null;
        var expires = inbox is null ? "" : Json.Str(inbox, "expiresAt");
        if (expires.Length > 0 && DateTimeOffset.TryParse(expires.Replace("Z", "+00:00"), out var dto))
            expiresAt = dto.ToUnixTimeMilliseconds();
        return new EmailInfo(channel, address, $"{inboxId}|{token}", expiresAt);
    }

    /// <summary>读取摘要列表并逐封拉取正文</summary>
    public static List<Email> GetEmails(string email, string? token)
    {
        var parts = (token ?? "").Split('|', 2);
        if (parts.Length != 2 || parts[0].Length == 0 || parts[1].Length == 0)
            throw new Exception("yelmail: 无效的会话令牌");
        var inboxId = parts[0];
        var inboxToken = parts[1];

        var listResp = Http.Get($"{ApiBase}/inboxes/{Uri.EscapeDataString(inboxId)}/messages",
            InboxHeaders(inboxToken));
        listResp.EnsureSuccess();
        var items = (Json.Parse(listResp.Body) as JsonObject)?["data"]?["items"] as JsonArray;
        var result = new List<Email>();
        if (items is null) return result;

        foreach (var item in items)
        {
            if (item is not JsonObject io) continue;
            var messageId = Json.Str(io, "id").Trim();
            if (messageId.Length == 0) continue;

            HttpResult detailResp;
            try
            {
                detailResp = Http.Get($"{ApiBase}/messages/{Uri.EscapeDataString(messageId)}",
                    InboxHeaders(inboxToken));
            }
            catch { continue; }
            if (!detailResp.Ok) continue;

            var detail = (Json.Parse(detailResp.Body) as JsonObject)?["data"] as JsonObject;
            if (detail is null) continue;

            var detailId = Json.Str(detail, "id");
            var from = detail["from"] is JsonObject fo
                ? Json.Str(fo, "address")
                : Json.Str(detail, "from");
            var flat = new Dictionary<string, object?>
            {
                ["id"] = detailId.Length > 0 ? detailId : messageId,
                ["from"] = from,
                ["subject"] = Json.Str(detail, "subject"),
                ["text"] = Json.Str(detail, "text"),
                ["html"] = Json.Str(detail, "html"),
                ["date"] = Json.Str(detail, "receivedAt"),
                ["attachments"] = Json.ToRaw(detail["attachments"]),
            };
            result.Add(Normalize.NormalizeEmail(flat, email));
        }
        return result;
    }
}

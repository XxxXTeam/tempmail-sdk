using System;
using System.Collections.Generic;
using System.Text.Json.Nodes;

namespace XxxXTeam.TempMail.Providers;

/// <summary>
/// imail — https://imail.us.cc
/// POST /v1/inbox 匿名创建并返回 access_token，读取时以 ?token= 鉴权；
/// 消息列表带 full=1 直接返回 text/html 正文。
/// 服务同时支持 rerouter.online / agpm.eu.cc / indev.eu.cc 等域名。
/// </summary>
public static class ImailUsCc
{
    private const string ApiBase = "https://imail.us.cc/v1";

    private static readonly string[] SupportedDomains =
    {
        "imail.us.cc", "rerouter.online", "agpm.eu.cc", "indev.eu.cc",
    };

    private static Dictionary<string, string> Headers() => new()
    {
        ["Accept"] = "application/json",
        ["Content-Type"] = "application/json",
    };

    /// <summary>判断域名是否在服务公开域名池内</summary>
    public static bool IsDomainSupported(string? domain)
    {
        var value = (domain ?? "").Trim().ToLowerInvariant();
        return value.Length > 0 && Array.IndexOf(SupportedDomains, value) >= 0;
    }

    /// <summary>创建邮箱，可选在服务支持的指定域名上生成</summary>
    public static EmailInfo Generate(string? domain, string channel)
    {
        var payload = new JsonObject();
        if (IsDomainSupported(domain)) payload["domain"] = domain!;
        var resp = Http.Post($"{ApiBase}/inbox", payload.ToJsonString(), "application/json", Headers());
        resp.EnsureSuccess();
        var data = Json.Parse(resp.Body) as JsonObject;
        var address = data is null ? "" : Json.Str(data, "address").Trim();
        var token = data is null ? "" : Json.Str(data, "access_token").Trim();
        if (address.Length == 0 || token.Length == 0)
            throw new Exception("imail: 无效的创建响应");
        return new EmailInfo(channel, address, token);
    }

    /// <summary>以 full=1 读取邮件列表（含正文）</summary>
    public static List<Email> GetEmails(string email, string? token)
    {
        var url = $"{ApiBase}/inbox/{Uri.EscapeDataString(email)}/messages" +
                  $"?full=1&token={Uri.EscapeDataString(token ?? "")}";
        var resp = Http.Get(url, new Dictionary<string, string> { ["Accept"] = "application/json" });
        resp.EnsureSuccess();
        var messages = (Json.Parse(resp.Body) as JsonObject)?["messages"] as JsonArray;
        var result = new List<Email>();
        if (messages is null) return result;

        foreach (var item in messages)
        {
            if (item is not JsonObject io) continue;
            var from = Json.Str(io, "from");
            if (from.Length == 0) from = Json.Str(io, "from_name");
            var flat = new Dictionary<string, object?>
            {
                ["id"] = Json.Str(io, "id"),
                ["from"] = from,
                ["subject"] = Json.Str(io, "subject"),
                ["text"] = Json.Str(io, "text"),
                ["html"] = Json.Str(io, "html"),
                ["received_at"] = Json.Str(io, "received_at"),
                ["attachments"] = Json.ToRaw(io["attachments"]),
            };
            result.Add(Normalize.NormalizeEmail(flat, email));
        }
        return result;
    }
}

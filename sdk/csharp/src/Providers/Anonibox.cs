using System;
using System.Collections.Generic;
using System.Text.Json.Nodes;

namespace XxxXTeam.TempMail.Providers;

/// <summary>
/// Anonibox — https://anonibox.com
/// 纯 REST，免 key，Bearer token 认证，24h TTL：
///   1. POST /api/inbox（body {}）→ 201 {address, token, expiresAt, ...}。
///   2. GET /api/inbox/{address}/messages（Bearer）→ {messages:[{id,from,
///      subject,receivedAt,preview,otp}]}。
///   3. GET /api/inbox/{address}/messages/{id}（Bearer）→ 净化后的 text + html
///      完整正文。
/// 读取凭据为创建时返回的 token。
///
/// 坑：anonibox.com 对所有请求 307 重定向到 www.anonibox.com，跟随跨子域
/// 重定向会丢弃 Authorization 头导致 401，因此直接请求 www 主机；
/// 地址进路径段必须 URL 编码（@ → %40）。
/// </summary>
public static class Anonibox
{
    private const string ApiBase = "https://www.anonibox.com/api";

    private const string Ua =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/136.0.0.0 Safari/537.36";

    /// <summary>请求通用头：浏览器 UA + Bearer（token 为空时不带）</summary>
    private static Dictionary<string, string> Headers(string? token)
    {
        var headers = new Dictionary<string, string>
        {
            ["Accept"] = "application/json",
            ["User-Agent"] = Ua,
        };
        if (!string.IsNullOrEmpty(token))
            headers["Authorization"] = "Bearer " + token;
        return headers;
    }

    /// <summary>匿名创建 anonibox 邮箱（24h TTL）</summary>
    public static EmailInfo Generate(string channel)
    {
        var resp = Http.Post($"{ApiBase}/inbox", "{}", "application/json", Headers(null));
        resp.EnsureSuccess();
        var root = Json.Parse(resp.Body) as JsonObject;
        var address = root is null ? "" : Json.Str(root, "address").Trim();
        var token = root is null ? "" : Json.Str(root, "token").Trim();
        if (address.Length == 0 || token.Length == 0)
            throw new Exception("anonibox: 创建响应缺少 address 或 token");
        return new EmailInfo(channel, address, token);
    }

    /// <summary>获取邮件列表并逐封拉取完整正文</summary>
    public static List<Email> GetEmails(string email, string? token)
    {
        var address = (email ?? "").Trim();
        if (address.Length == 0) throw new Exception("anonibox: 邮箱地址为空");
        var bearer = (token ?? "").Trim();
        if (bearer.Length == 0) throw new Exception("anonibox: token 为空");
        var pathAddress = Uri.EscapeDataString(address);

        var listResp = Http.Get($"{ApiBase}/inbox/{pathAddress}/messages", Headers(bearer));
        listResp.EnsureSuccess();
        var rows = (Json.Parse(listResp.Body) as JsonObject)?["messages"] as JsonArray;
        var result = new List<Email>();
        if (rows is null) return result;

        foreach (var item in rows)
        {
            if (item is not JsonObject io) continue;
            var messageId = Json.Str(io, "id").Trim();
            var textBody = "";
            var htmlBody = "";

            /* 详情提供净化后的 text + html 完整正文，单封失败不影响其余 */
            if (messageId.Length > 0)
            {
                try
                {
                    var detailResp = Http.Get(
                        $"{ApiBase}/inbox/{pathAddress}/messages/{Uri.EscapeDataString(messageId)}",
                        Headers(bearer));
                    if (detailResp.Ok)
                    {
                        var detail = Json.Parse(detailResp.Body) as JsonObject;
                        if (detail is not null)
                        {
                            textBody = Json.Str(detail, "text");
                            htmlBody = Json.Str(detail, "html");
                        }
                    }
                }
                catch
                {
                    // 单封详情失败不影响其余邮件
                }
            }

            var flat = new Dictionary<string, object?>
            {
                ["id"] = messageId,
                ["from"] = Json.Str(io, "from"),
                ["to"] = address,
                ["subject"] = Json.Str(io, "subject"),
                ["text"] = textBody,
                ["html"] = htmlBody,
                ["receivedAt"] = Json.Str(io, "receivedAt"),
            };
            result.Add(Normalize.NormalizeEmail(flat, address));
        }
        return result;
    }
}

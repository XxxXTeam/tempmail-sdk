using System;
using System.Collections.Generic;
using System.Text;
using System.Text.Json.Nodes;

namespace XxxXTeam.TempMail.Providers;

/// <summary>
/// StopMailing — https://stopmailing.net
/// 匿名 POST /api/emails 创建地址（默认 10 分钟 TTL）；列表
/// GET /api/emails/{address}/messages 摘要已带 body，逐封
/// GET /api/emails/{address}/messages/{id} 取 body + body_html。
/// 地址本身即读取凭据，token 可为空。
/// 注意：服务端 JSON 字符串内存在未转义控制字符，解析前需净化。
/// </summary>
public static class Stopmailing
{
    private const string ApiBase = "https://stopmailing.net/api";

    private static Dictionary<string, string> Headers() => new()
    {
        ["Accept"] = "application/json",
    };

    /// <summary>仅在 JSON 字符串字面量内转义裸控制字符，跳过已转义序列</summary>
    private static string SanitizeJson(string raw)
    {
        var sb = new StringBuilder(raw.Length + 16);
        var inString = false;
        var escaped = false;
        foreach (var c in raw)
        {
            if (inString)
            {
                if (escaped)
                {
                    escaped = false;
                    sb.Append(c);
                    continue;
                }
                switch (c)
                {
                    case '\\':
                        escaped = true;
                        sb.Append(c);
                        break;
                    case '"':
                        inString = false;
                        sb.Append(c);
                        break;
                    case '\n':
                        sb.Append("\\n");
                        break;
                    case '\r':
                        sb.Append("\\r");
                        break;
                    case '\t':
                        sb.Append("\\t");
                        break;
                    default:
                        sb.Append(c);
                        break;
                }
                continue;
            }
            if (c == '"') inString = true;
            sb.Append(c);
        }
        return sb.ToString();
    }

    /// <summary>解析净化后的 JSON 根对象</summary>
    private static JsonObject ParseBody(string body)
    {
        var root = Json.Parse(SanitizeJson(body)) as JsonObject;
        if (root is null) throw new Exception("stopmailing: JSON 解析失败");
        return root;
    }

    /// <summary>匿名创建 stopmailing 邮箱：地址本身即读取凭据</summary>
    public static EmailInfo Generate(string channel)
    {
        var resp = Http.Post($"{ApiBase}/emails", null, null, Headers());
        resp.EnsureSuccess();
        var root = ParseBody(resp.Body);
        var email = (root["email"] as JsonObject) is { } e
            ? Json.Str(e, "address").Trim()
            : "";
        if (email.Length == 0) throw new Exception("stopmailing: 无效的创建响应");
        return new EmailInfo(channel, email, "");
    }

    /// <summary>获取邮件列表并逐封补全正文</summary>
    public static List<Email> GetEmails(string email, string? token)
    {
        var address = (email ?? "").Trim();
        if (address.Length == 0) throw new Exception("stopmailing: 邮箱地址为空");
        var pathAddress = Uri.EscapeDataString(address).Replace("%40", "@");

        var listResp = Http.Get($"{ApiBase}/emails/{pathAddress}/messages", Headers());
        listResp.EnsureSuccess();
        var root = ParseBody(listResp.Body);
        var messages = root["messages"] as JsonArray;
        var result = new List<Email>();
        if (messages is null) return result;

        foreach (var item in messages)
        {
            if (item is not JsonObject io) continue;
            var messageId = Json.Str(io, "id").Trim();
            var bodyText = Json.Str(io, "body");
            var bodyHtml = "";

            /* 详情接口提供 text + html 双版本，单封失败不影响其余 */
            if (messageId.Length > 0)
            {
                try
                {
                    var detailResp = Http.Get(
                        $"{ApiBase}/emails/{pathAddress}/messages/{messageId}", Headers());
                    if (detailResp.Ok)
                    {
                        var detail = ParseBody(detailResp.Body);
                        var detailText = Json.Str(detail, "body");
                        if (detailText.Trim().Length > 0) bodyText = detailText;
                        bodyHtml = Json.Str(detail, "body_html");
                    }
                }
                catch
                {
                    // 单封详情失败不影响其余邮件
                }
            }

            var date = Json.Str(io, "date");
            if (date.Length == 0) date = Json.Str(io, "received_at");
            var flat = new Dictionary<string, object?>
            {
                ["id"] = messageId,
                ["from"] = Json.Str(io, "from"),
                ["to"] = Json.Str(io, "to"),
                ["subject"] = Json.Str(io, "subject"),
                ["body"] = bodyText,
                ["html"] = bodyHtml,
                ["date"] = date,
            };
            result.Add(Normalize.NormalizeEmail(flat, address));
        }
        return result;
    }
}

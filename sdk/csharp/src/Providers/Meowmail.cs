using System;
using System.Collections.Generic;
using System.Text.Json.Nodes;

namespace XxxXTeam.TempMail.Providers;

/// <summary>
/// MeowMail — https://meowmail.in
/// 匿名 POST /api/v1/inboxes（body {}，默认域名 catpost.site，TTL 1 小时）
/// 返回 data.address；列表 GET /api/v1/inboxes/{address}/emails 列摘要，
/// 逐封 GET /api/v1/emails/{id} 取 text_body + html_body。
/// 读取端点免密钥，地址本身即凭据。
/// </summary>
public static class Meowmail
{
    private const string ApiBase = "https://api.meowmail.in/api/v1";

    private static Dictionary<string, string> Headers() => new()
    {
        ["Accept"] = "application/json",
        ["Content-Type"] = "application/json",
    };

    /// <summary>匿名创建 meowmail 邮箱（默认随机域名）</summary>
    public static EmailInfo Generate(string channel)
    {
        var resp = Http.Post($"{ApiBase}/inboxes", "{}", "application/json", Headers());
        resp.EnsureSuccess();
        var data = (Json.Parse(resp.Body) as JsonObject)?["data"] as JsonObject;
        var address = data is null ? "" : Json.Str(data, "address").Trim();
        if (address.Length == 0) throw new Exception("meowmail: 无效的创建响应");
        return new EmailInfo(channel, address, "");
    }

    /// <summary>获取邮件列表并逐封补全正文</summary>
    public static List<Email> GetEmails(string email, string? token)
    {
        var address = (email ?? "").Trim();
        if (address.Length == 0) throw new Exception("meowmail: 邮箱地址为空");
        var pathAddress = Uri.EscapeDataString(address).Replace("%40", "@");

        var listResp = Http.Get($"{ApiBase}/inboxes/{pathAddress}/emails", Headers());
        listResp.EnsureSuccess();
        var rows = (Json.Parse(listResp.Body) as JsonObject)?["data"] as JsonArray;
        var result = new List<Email>();
        if (rows is null) return result;

        foreach (var item in rows)
        {
            if (item is not JsonObject io) continue;
            var messageId = Json.Str(io, "id").Trim();
            var textBody = "";
            var htmlBody = "";

            /* 详情接口提供 text_body + html_body，单封失败不影响其余 */
            if (messageId.Length > 0)
            {
                try
                {
                    var detailResp = Http.Get(
                        $"{ApiBase}/emails/{Uri.EscapeDataString(messageId)}", Headers());
                    if (detailResp.Ok)
                    {
                        var detail = (Json.Parse(detailResp.Body) as JsonObject)?["data"] as JsonObject;
                        if (detail is not null)
                        {
                            textBody = Json.Str(detail, "text_body");
                            htmlBody = Json.Str(detail, "html_body");
                        }
                    }
                }
                catch
                {
                    // 单封详情失败不影响其余邮件
                }
            }

            var to = Json.Str(io, "address");
            var flat = new Dictionary<string, object?>
            {
                ["id"] = messageId,
                ["from"] = Json.Str(io, "sender"),
                ["to"] = to.Length > 0 ? to : address,
                ["subject"] = Json.Str(io, "subject"),
                ["body"] = textBody,
                ["html"] = htmlBody,
                ["received_at"] = Json.Str(io, "received_at"),
            };
            result.Add(Normalize.NormalizeEmail(flat, address));
        }
        return result;
    }
}

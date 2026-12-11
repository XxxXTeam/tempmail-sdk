using System;
using System.Collections.Generic;
using System.Text.Json.Nodes;

namespace XxxXTeam.TempMail.Providers;

/// <summary>
/// Agent Temp Mail — https://agent-temp-mail.com
/// POST /v1/bootstrap 返回地址与 Ed25519 私钥（PKCS8 base64url），
/// 私钥作为 Bearer 令牌调用 /v1/easy 工具接口读取邮件；正文只提供纯文本。
/// </summary>
public static class AgentTempMail
{
    private const string ApiBase = "https://agent-temp-mail.com";

    private static Dictionary<string, string> Headers() => new()
    {
        ["Accept"] = "application/json",
        ["Content-Type"] = "application/json",
    };

    /// <summary>调用 /v1/easy 工具接口并返回 result 对象</summary>
    private static JsonObject Easy(string token, string tool, JsonObject arguments)
    {
        var payload = Json.Serialize(new Dictionary<string, object?>
        {
            ["tool"] = tool,
            ["arguments"] = arguments,
        });
        var headers = Headers();
        headers["Authorization"] = $"Bearer {token}";
        var resp = Http.Post($"{ApiBase}/v1/easy", payload, "application/json", headers);
        resp.EnsureSuccess();
        var result = (Json.Parse(resp.Body) as JsonObject)?["result"] as JsonObject;
        if (result is null) throw new Exception("agent-temp-mail: 无效的响应");
        return result;
    }

    /// <summary>生成密钥派生地址，私钥即读取凭据</summary>
    public static EmailInfo Generate(string channel)
    {
        var resp = Http.Post($"{ApiBase}/v1/bootstrap", "{}", "application/json", Headers());
        resp.EnsureSuccess();
        var data = Json.Parse(resp.Body) as JsonObject;
        var address = data is null ? "" : Json.Str(data, "address").Trim();
        var key = data is null ? "" : Json.Str(data, "private_key_pkcs8").Trim();
        if (address.Length == 0 || key.Length == 0)
            throw new Exception("agent-temp-mail: 无效的创建响应");
        return new EmailInfo(channel, address, key);
    }

    /// <summary>列出消息元数据并逐封读取正文</summary>
    public static List<Email> GetEmails(string email, string? token)
    {
        var page = Easy(token ?? "", "list_messages", new JsonObject());
        var messages = page["messages"] as JsonArray;
        var result = new List<Email>();
        if (messages is null) return result;

        foreach (var item in messages)
        {
            if (item is not JsonObject io) continue;
            var messageId = Json.Str(io, "id").Trim();
            if (messageId.Length == 0) continue;

            JsonObject raw;
            try
            {
                raw = Easy(token ?? "", "get_message",
                    new JsonObject { ["message_id"] = messageId });
            }
            catch { continue; }

            var rawId = Json.Str(raw, "id");
            var flat = new Dictionary<string, object?>
            {
                ["id"] = rawId.Length > 0 ? rawId : messageId,
                ["from"] = Json.Str(raw, "sender"),
                ["subject"] = Json.Str(raw, "subject"),
                ["text"] = Json.Str(raw, "text"),
                ["received_at"] = Json.Str(raw, "received_at"),
            };
            result.Add(Normalize.NormalizeEmail(flat, email));
        }
        return result;
    }
}

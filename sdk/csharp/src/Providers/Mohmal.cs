using System;
using System.Collections.Generic;
using System.Net;
using System.Text.RegularExpressions;

namespace XxxXTeam.TempMail.Providers;

/// <summary>
/// Mohmal — https://www.mohmal.com
/// 会话型（connect.sid Cookie）：
///   1. GET /en 首页建立初始会话。
///   2. POST /en/create/random 随机分配地址，302 跳转 /en/inbox 并下发 connect.sid；
///      不跟随重定向以读取 302 响应头中的 Set-Cookie。
///   3. GET /en/inbox 解析 data-email="xxx@yyy" 与 &lt;tr data-msg-id="N"&gt; 邮件摘要。
///   4. GET /en/message/{id} 返回该封完整 HTML 正文。
/// 会话隔离：使用禁用 Cookie 容器的裸客户端，读取时显式携带 token 中的 Cookie 头。
/// </summary>
public static class Mohmal
{
    private const string BaseUrl = "https://www.mohmal.com";

    private static readonly Regex AddressRe = new(
        @"data-email=""([^""]+@[^""]+)""", RegexOptions.Compiled);
    private static readonly Regex ItemRe = new(
        @"(?is)<tr data-msg-id=""(\d+)""[^>]*>(.*?)</tr>", RegexOptions.Compiled);
    private static readonly Regex SubjectRe = new(
        @"(?is)<td class=""subject"">(.*?)</td>", RegexOptions.Compiled);
    private static readonly Regex TimeRe = new(
        @"(?is)<td class=""time"">(.*?)</td>", RegexOptions.Compiled);
    private static readonly Regex SenderRe = new(
        @"(?is)<td class=""sender"">(.*?)</td>", RegexOptions.Compiled);
    private static readonly Regex TagRe = new("<[^>]*>", RegexOptions.Compiled);

    /// <summary>设置 mohmal 页面请求的通用浏览器头</summary>
    private static Dictionary<string, string> PageHeaders(string referer)
    {
        var headers = new Dictionary<string, string>
        {
            ["Accept"] = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            ["Accept-Language"] = "en-US,en;q=0.9",
        };
        if (referer.Length > 0) headers["Referer"] = referer;
        return headers;
    }

    /// <summary>去除 HTML 标签与实体，用于列表摘要字段</summary>
    private static string StripTags(string raw)
        => WebUtility.HtmlDecode(TagRe.Replace(raw ?? "", "")).Trim();

    /// <summary>带会话拉取 /en/inbox</summary>
    private static HttpResult FetchInbox(string cookie)
    {
        var headers = PageHeaders($"{BaseUrl}/en");
        headers["Cookie"] = cookie;
        var resp = Http.RawGet($"{BaseUrl}/en/inbox", headers);
        resp.EnsureSuccess();
        return resp;
    }

    /// <summary>匿名创建 mohmal 邮箱：首页建会话 → create/random 分配地址</summary>
    public static EmailInfo Generate(string channel)
    {
        var home = Http.RawGet($"{BaseUrl}/en", PageHeaders(""));
        home.EnsureSuccess();
        var cookie = ProviderHttpUtil.MergeCookies("", home);

        /* 不跟随 302，从响应头收集 connect.sid，并携带首页建立的初始会话 */
        var createHeaders = PageHeaders($"{BaseUrl}/en");
        if (cookie.Length > 0) createHeaders["Cookie"] = cookie;
        var create = Http.RawPost($"{BaseUrl}/en/create/random", null, null,
            createHeaders, followRedirect: false);
        cookie = ProviderHttpUtil.MergeCookies(cookie, create);
        if (cookie.Length == 0)
            throw new Exception("mohmal: 未获取到会话 Cookie");

        var inbox = FetchInbox(cookie);
        var match = AddressRe.Match(inbox.Body);
        if (!match.Success)
            throw new Exception("mohmal: 收件箱页未返回邮箱地址");
        return new EmailInfo(channel, match.Groups[1].Value, cookie);
    }

    /// <summary>获取邮件列表并逐封拉取正文</summary>
    public static List<Email> GetEmails(string email, string? token)
    {
        var cookie = (token ?? "").Trim();
        if (cookie.Length == 0)
            throw new Exception("mohmal: token 为空（缺少会话）");

        var inbox = FetchInbox(cookie);
        var result = new List<Email>();
        foreach (Match item in ItemRe.Matches(inbox.Body))
        {
            var messageId = item.Groups[1].Value;
            var row = item.Groups[2].Value;
            var subject = StripTags(SubjectRe.Match(row).Groups[1].Value);
            var date = StripTags(TimeRe.Match(row).Groups[1].Value);
            var from = StripTags(SenderRe.Match(row).Groups[1].Value);

            var bodyHtml = "";
            try
            {
                var headers = PageHeaders($"{BaseUrl}/en/inbox");
                headers["Cookie"] = cookie;
                var detail = Http.RawGet($"{BaseUrl}/en/message/{messageId}", headers);
                if (detail.Ok) bodyHtml = detail.Body;
            }
            catch
            {
                // 单封详情失败不影响其余邮件
            }

            var flat = new Dictionary<string, object?>
            {
                ["id"] = messageId,
                ["from"] = from,
                ["to"] = email,
                ["subject"] = subject,
                ["body"] = bodyHtml,
                ["date"] = date,
            };
            result.Add(Normalize.NormalizeEmail(flat, email));
        }
        return result;
    }
}

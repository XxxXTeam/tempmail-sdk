using System;
using System.Collections.Generic;
using System.Net;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace XxxXTeam.TempMail.Providers;

/// <summary>
/// Livewire2 引擎 — txen.de 与 burnermailbox.com 共用的 Laravel Livewire 协议。
///
/// 建箱流程（严格按序）：
///   1. GET base → 组件1（x-data 含 in_app: true）的 wire:initial-data 提供
///      fingerprint + serverMemo（data.domains 为域名数组）；hidden input 为 CSRF。
///   2. POST actions：syncInput user + callMethod setDomain，响应 serverMemo
///      的 data/checksum/htmlHash 滚动合并进请求 memo。
///   3. POST actions：callMethod create 建箱；effects.dispatches[0].data.type
///      为 error 表示失败（如每日限额）。
///   4. GET mailbox（Referer: base）→ 组件2 的 fingerprint/serverMemo。
///   5. POST actions：fireEvent syncEmail [email]。
///   6. POST app：fireEvent syncEmail + fetchMessages → 初始 messages，
///      合并响应 serverMemo 后连同 fingerprint 存入 token。
/// 收信：POST app fireEvent fetchMessages → serverMemo.data.messages[]，
/// 每项 {id,date,subject,sender_email,content}，content 即完整 HTML 正文；
/// serverMemo.data 含 error 键视为失败。
///
/// 协议坑：
///   - wire:initial-data 是 HTML 属性内的 JSON，属性值中的引号转义为 &amp;quot;，
///     必须先 HTML 反转义再解析。
///   - 每次 POST 必须带 x-csrf-token 与 x-livewire: true 头，全程浏览器 UA。
/// </summary>
public static class Livewire2
{
    /// <summary>站点 URL 集与错误日志标签</summary>
    private sealed record Site(string Label, string Base, string ActionsUrl, string AppUrl, string MailboxUrl);

    private static readonly Site TxenSite =
        new("txen-de", "https://txen.de",
            "https://txen.de/livewire/message/frontend.actions",
            "https://txen.de/livewire/message/frontend.app",
            "https://txen.de/mailbox/");

    private static readonly Site BurnerSite =
        new("burnermailbox", "https://burnermailbox.com",
            "https://burnermailbox.com/livewire/message/frontend.actions",
            "https://burnermailbox.com/livewire/message/frontend.app",
            "https://burnermailbox.com/mailbox/");

    private const string Ua =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/136.0.0.0 Safari/537.36";

    private static readonly Regex InitialDataRe =
        new("wire:initial-data\\s*=\\s*\"([^\"]*)\"", RegexOptions.Compiled);
    private static readonly Regex InputTagRe = new("<input\\b[^>]*>", RegexOptions.Compiled);
    private static readonly Regex HiddenTypeRe =
        new("type\\s*=\\s*[\"']hidden[\"']", RegexOptions.Compiled);
    private static readonly Regex InputValueRe =
        new("value\\s*=\\s*\"([^\"]*)\"", RegexOptions.Compiled);
    private const string Chars = "abcdefghijklmnopqrstuvwxyz0123456789";

    private static string Rand(int n)
    {
        var r = Random.Shared;
        var buf = new char[n];
        for (var i = 0; i < n; i++) buf[i] = Chars[r.Next(Chars.Length)];
        return new string(buf);
    }

    /// <summary>6-15 位随机本地名</summary>
    private static string RandLocal() => Rand(6 + Random.Shared.Next(10));

    /// <summary>提取首个 hidden input 的 value 作为 CSRF token</summary>
    private static string FindCsrf(string page)
    {
        foreach (Match tag in InputTagRe.Matches(page))
        {
            if (!HiddenTypeRe.IsMatch(tag.Value)) continue;
            var v = InputValueRe.Match(tag.Value);
            if (v.Success) return WebUtility.HtmlDecode(v.Groups[1].Value);
        }
        return "";
    }

    /// <summary>
    /// 按 x-data 标记提取组件 wire:initial-data（div 或 main）。
    /// 属性顺序不固定（x-data 可能在 wire:initial-data 之后），故扫描完整开标签：
    /// 引号感知地找到标签结束的 '>'（属性值内的 '>' 不截断），
    /// 要求整个标签含 wire:initial-data、x-data 与 marker。
    /// 返回 HTML 反转义后的 JSON 字符串。
    /// </summary>
    private static string FindComponent(string page, string marker)
    {
        var i = 0;
        while (i < page.Length)
        {
            var lt = page.IndexOf('<', i);
            if (lt < 0) break;
            var span = page.AsSpan(lt);
            var isDiv = span.StartsWith("<div") && lt + 4 < page.Length &&
                        " \t\n\r>".Contains(page[lt + 4]);
            var isMain = span.StartsWith("<main") && lt + 5 < page.Length &&
                         " \t\n\r>".Contains(page[lt + 5]);
            if (!isDiv && !isMain)
            {
                i = lt + 1;
                continue;
            }

            var end = -1;
            var quote = '\0';
            for (var j = lt + 1; j < page.Length; j++)
            {
                var c = page[j];
                if (quote != '\0')
                {
                    if (c == quote) quote = '\0';
                    continue;
                }
                if (c is '"' or '\'')
                {
                    quote = c;
                    continue;
                }
                if (c == '>')
                {
                    end = j;
                    break;
                }
            }
            if (end < 0) break;
            var tag = page.Substring(lt, end + 1 - lt);
            i = end + 1;
            if (!tag.Contains("wire:initial-data") || !tag.Contains("x-data") ||
                !tag.Contains(marker)) continue;
            var m = InitialDataRe.Match(tag);
            if (m.Success) return WebUtility.HtmlDecode(m.Groups[1].Value);
        }
        return "";
    }

    /// <summary>GET 页面（可带 Referer 与会话 Cookie），并合并响应 Set-Cookie</summary>
    private static string GetPage(Site site, string url, string referer, string cookie, out string newCookie)
    {
        var headers = new Dictionary<string, string>
        {
            ["Accept"] = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            ["User-Agent"] = Ua,
        };
        if (referer.Length > 0) headers["Referer"] = referer;
        if (cookie.Length > 0) headers["Cookie"] = cookie;
        var resp = Http.RawGet(url, headers);
        resp.EnsureSuccess();
        newCookie = ProviderHttpUtil.MergeCookies(cookie, resp);
        return resp.Body;
    }

    /// <summary>POST Livewire 端点，并合并响应 Set-Cookie（Laravel CSRF 校验绑定会话）</summary>
    private static JsonObject Post(Site site, string url, string body, string csrf, string cookie,
        out string newCookie)
    {
        var headers = new Dictionary<string, string>
        {
            ["Accept"] = "text/html, application/json",
            ["User-Agent"] = Ua,
            ["X-Livewire"] = "true",
            ["X-CSRF-TOKEN"] = csrf,
        };
        if (cookie.Length > 0) headers["Cookie"] = cookie;
        var resp = Http.RawPost(url, body, "application/json", headers);
        resp.EnsureSuccess();
        newCookie = ProviderHttpUtil.MergeCookies(cookie, resp);
        return Json.Parse(resp.Body) as JsonObject
            ?? throw new Exception($"livewire2({site.Label}): 响应不是有效 JSON");
    }

    private static object UpdateSyncInput(string local) => new
    {
        type = "syncInput",
        payload = new { id = Rand(4), name = "user", value = local },
    };

    private static object UpdateCall(string method, string? param) => new
    {
        type = "callMethod",
        payload = param is null
            ? (object)new { id = Rand(4), method, @params = Array.Empty<string>() }
            : new { id = Rand(4), method, @params = new[] { param } },
    };

    private static object UpdateEvent(string evt, string? param) => new
    {
        type = "fireEvent",
        payload = param is null
            ? (object)new { id = Rand(4), @event = evt, @params = Array.Empty<string>() }
            : new { id = Rand(4), @event = evt, @params = new[] { param } },
    };

    /// <summary>组装 POST body：{fingerprint, serverMemo, updates}</summary>
    private static string Payload(JsonNode fp, JsonObject memo, object[] updates) =>
        Json.Serialize(new Dictionary<string, object?>
        {
            ["fingerprint"] = fp.DeepClone(),
            ["serverMemo"] = memo.DeepClone(),
            ["updates"] = updates,
        });

    /// <summary>用响应 serverMemo 的 data/checksum/htmlHash 滚动合并请求 memo</summary>
    private static void MergeMemo(JsonObject memo, JsonObject respRoot)
    {
        if (respRoot["serverMemo"] is not JsonObject rm) return;
        if (memo["data"] is JsonObject md && rm["data"] is JsonObject rd)
        {
            foreach (var kv in rd) md[kv.Key] = kv.Value?.DeepClone();
        }
        if (rm["checksum"] is not null) memo["checksum"] = rm["checksum"]!.DeepClone();
        if (rm["htmlHash"] is not null) memo["htmlHash"] = rm["htmlHash"]!.DeepClone();
    }

    /// <summary>匿名创建邮箱（严格 6 步），channel 用于渠道归属</summary>
    private static EmailInfo Generate(Site site, string channel)
    {
        /* 步骤1：首页组件1 + CSRF；cookie 贯穿全程（Laravel CSRF 校验绑定会话）。
           站点/CDN 会间歇下发缺 user/domain 字段的旧渲染变体，其 checksum 与完整
           memo 不匹配会导致后续 POST 500，故残缺时重取首页（最多 3 次）。 */
        var cookie = "";
        var csrf = "";
        JsonObject? c1 = null;
        for (var attempt = 0; attempt < 3 && c1 is null; attempt++)
        {
            var page = GetPage(site, site.Base, "", cookie, out cookie);
            var csrfTry = FindCsrf(page);
            var comp1Try = FindComponent(page, "in_app: true");
            if (csrfTry.Length == 0 || comp1Try.Length == 0) continue;
            var parsed = Json.Parse(comp1Try) as JsonObject;
            if ((parsed?["serverMemo"] as JsonObject)?["data"] is JsonObject dataTry &&
                dataTry.ContainsKey("user") && dataTry.ContainsKey("domain"))
            {
                c1 = parsed;
                csrf = csrfTry;
            }
        }
        if (c1 is null)
            throw new Exception($"livewire2({site.Label}): 首页组件 memo 残缺（缺少 user/domain），重取未恢复");
        var fp1 = c1["fingerprint"] ?? throw new Exception($"livewire2({site.Label}): 组件1缺少 fingerprint");
        var memo1 = c1["serverMemo"] as JsonObject
            ?? throw new Exception($"livewire2({site.Label}): 组件1缺少 serverMemo");
        var domain = "";
        if (memo1["data"] is JsonObject d1 && d1["domains"] is JsonArray domains && domains.Count > 0)
            domain = Json.NodeToString(domains[0]).Trim();
        if (domain.Length == 0)
            throw new Exception($"livewire2({site.Label}): 组件1缺少域名池");
        var local = RandLocal();

        /* 步骤2：syncInput user + setDomain，响应 memo 滚动合并 */
        var r2 = Post(site, site.ActionsUrl,
            Payload(fp1, memo1, new[] { UpdateSyncInput(local), UpdateCall("setDomain", domain) }),
            csrf, cookie, out cookie);
        MergeMemo(memo1, r2);

        /* 步骤3：create 建箱；effects.dispatches 的 error 为站点限额等失败 */
        var r3 = Post(site, site.ActionsUrl,
            Payload(fp1, memo1, new object[] { UpdateCall("create", null) }), csrf, cookie, out cookie);
        if ((r3["effects"] as JsonObject)?["dispatches"] is JsonArray dispatches &&
            dispatches.Count > 0 && dispatches[0] is JsonObject d0 &&
            d0["data"] is JsonObject dd && Json.Str(dd, "type") == "error")
            throw new Exception($"livewire2({site.Label}): 创建失败: {Json.Str(dd, "message")}");
        MergeMemo(memo1, r3);

        var email = $"{local}@{domain}";

        /* 步骤4：mailbox 页组件2（frontend.app，x-data 标记 id: 0；同 Go 实现） */
        var mbox = GetPage(site, site.MailboxUrl, site.Base, cookie, out cookie);
        var comp2Raw = FindComponent(mbox, "id: 0");
        if (comp2Raw.Length == 0)
            throw new Exception($"livewire2({site.Label}): mailbox 页缺少组件2");
        var c2 = Json.Parse(comp2Raw) as JsonObject
            ?? throw new Exception($"livewire2({site.Label}): 组件2解析失败");
        var fp2 = c2["fingerprint"] ?? throw new Exception($"livewire2({site.Label}): 组件2缺少 fingerprint");
        var memo2 = c2["serverMemo"] as JsonObject
            ?? throw new Exception($"livewire2({site.Label}): 组件2缺少 serverMemo");

        /* 步骤5：mailbox 组件同步地址 */
        Post(site, site.ActionsUrl,
            Payload(fp2, memo2, new[] { UpdateEvent("syncEmail", email) }), csrf, cookie, out cookie);

        /* 步骤6：syncEmail + fetchMessages → 初始 messages，合并 memo2 入 token */
        var r6 = Post(site, site.AppUrl,
            Payload(fp2, memo2, new object[] { UpdateEvent("syncEmail", email), UpdateEvent("fetchMessages", null) }),
            csrf, cookie, out cookie);
        if ((r6["serverMemo"] as JsonObject)?["data"] is JsonObject sd6 && sd6["error"] is not null)
            throw new Exception($"livewire2({site.Label}): 同步失败: {Json.Str(sd6, "error")}");
        MergeMemo(memo2, r6);

        /* 会话凭据：fingerprint + 合并后的 serverMemo + csrf + Cookie + 端点 URL */
        var token = Json.Serialize(new Dictionary<string, object?>
        {
            ["label"] = site.Label,
            ["csrf"] = csrf,
            ["cookie"] = cookie,
            ["actionsUrl"] = site.ActionsUrl,
            ["appUrl"] = site.AppUrl,
            ["email"] = email,
            ["fingerprint"] = fp2.DeepClone(),
            ["serverMemo"] = memo2.DeepClone(),
        });
        return new EmailInfo(channel, email, token);
    }

    /// <summary>通用收信：fetchMessages 轮询，content 即完整 HTML 正文</summary>
    private static List<Email> GetEmails(string email, string? token)
    {
        var address = (email ?? "").Trim();
        if (address.Length == 0) throw new Exception("livewire2: 邮箱地址为空");
        var sess = Json.Parse(token ?? "") as JsonObject
            ?? throw new Exception("livewire2: token 解析失败");
        var label = Json.Str(sess, "label");
        var csrf = Json.Str(sess, "csrf");
        var app = Json.Str(sess, "appUrl");
        var fp = sess["fingerprint"] ?? throw new Exception("livewire2: token 缺少会话字段");
        var memo = sess["serverMemo"] as JsonObject
            ?? throw new Exception("livewire2: token 缺少会话字段");
        if (csrf.Length == 0 || app.Length == 0)
            throw new Exception("livewire2: token 缺少会话字段");

        var site = new Site(label.Length > 0 ? label : "livewire2", "", "", app, "");
        var cookie = Json.Str(sess, "cookie");
        /* 收信只读会话：响应 Set-Cookie 不回存 token */
        var resp = Post(site, app,
            Payload(fp, memo, new object[] { UpdateEvent("fetchMessages", null) }), csrf,
            cookie, out _);

        var result = new List<Email>();
        if ((resp["serverMemo"] as JsonObject)?["data"] is not JsonObject sd) return result;
        if (sd["error"] is not null)
            throw new Exception($"livewire2({site.Label}): 收信返回 error: {Json.Str(sd, "error")}");
        if (sd["messages"] is not JsonArray rows) return result;

        foreach (var item in rows)
        {
            if (item is not JsonObject io) continue;
            var flat = new Dictionary<string, object?>
            {
                ["id"] = Json.Str(io, "id"),
                ["from"] = Json.Str(io, "sender_email"),
                ["to"] = address,
                ["subject"] = Json.Str(io, "subject"),
                ["html"] = Json.Str(io, "content"),
                ["date"] = Json.Str(io, "date"),
            };
            result.Add(Normalize.NormalizeEmail(flat, address));
        }
        return result;
    }

    /// <summary>txen.de 建箱</summary>
    internal static EmailInfo TxenGenerate(string channel) => Generate(TxenSite, channel);

    /// <summary>txen.de 收信</summary>
    internal static List<Email> TxenGetEmails(string email, string? token) => GetEmails(email, token);

    /// <summary>burnermailbox 建箱</summary>
    internal static EmailInfo BurnerGenerate(string channel) => Generate(BurnerSite, channel);

    /// <summary>burnermailbox 收信</summary>
    internal static List<Email> BurnerGetEmails(string email, string? token) => GetEmails(email, token);
}

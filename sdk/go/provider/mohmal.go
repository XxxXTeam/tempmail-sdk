package provider

import (
	"encoding/json"
	"fmt"
	"io"
	"regexp"
	"strings"

	http "github.com/bogdanfinn/fhttp"
)

/*
 * mohmal（mohmal.com）临时邮箱渠道，会话型（connect.sid）。
 * 平台流程：
 *   1. GET /en 首页建立初始会话。
 *   2. POST /en/create/random 随机分配地址，302 跳转 /en/inbox 并下发 connect.sid。
 *   3. GET /en/inbox 解析 <div class="email" data-email="xxx@yyy"> 与
 *      <tr data-msg-id="N"> 邮件摘要（subject/time/sender 三个 td）。
 *   4. GET /en/message/{id} 返回该封完整 HTML 正文。
 * 会话隔离：无 Cookie 罐客户端 + 请求级显式 "Cookie: connect.sid=..."。
 */
const mohmalBaseURL = "https://www.mohmal.com"

var (
	/* 收件箱页的地址：<div class="email" data-email="xxx@yyy"> */
	mohmalAddressRe = regexp.MustCompile(`data-email="([^"]+@[^"]+)"`)
	/* 邮件行：<tr data-msg-id="N" class="unseen"> ... </tr> */
	mohmalItemRe = regexp.MustCompile(`(?is)<tr data-msg-id="(\d+)"[^>]*>(.*?)</tr>`)
	/* 行内三列 */
	mohmalSubjectRe = regexp.MustCompile(`(?is)<td class="subject">(.*?)</td>`)
	mohmalTimeRe    = regexp.MustCompile(`(?is)<td class="time">(.*?)</td>`)
	mohmalSenderRe  = regexp.MustCompile(`(?is)<td class="sender">(.*?)</td>`)
)

/* stripHTMLTags 去除 HTML 标签与常见实体，用于列表摘要字段 */
func stripHTMLTags(s string) string {
	s = regexp.MustCompile(`<[^>]*>`).ReplaceAllString(s, "")
	replacer := strings.NewReplacer(
		"&amp;", "&", "&nbsp;", " ", "&lt;", "<", "&gt;", ">",
		"&quot;", "\"", "&#39;", "'", "&#039;", "'",
	)
	return strings.TrimSpace(replacer.Replace(s))
}

/* mohmalToken 会话票证：connect.sid Cookie 头 */
type mohmalToken struct {
	Cookie string `json:"cookie"`
}

/* mohmalSetPageHeaders 设置 mohmal 页面请求的通用浏览器头 */
func mohmalSetPageHeaders(req *http.Request, referer string) {
	req.Header.Set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
	req.Header.Set("Accept-Language", "en-US,en;q=0.9")
	req.Header.Set("User-Agent", getCurrentUA())
	if referer != "" {
		req.Header.Set("Referer", referer)
	}
}

/* mohmalFetchInbox 带会话拉取 /en/inbox 原始 HTML */
func mohmalFetchInbox(cookie string) ([]byte, error) {
	req, err := http.NewRequest("GET", mohmalBaseURL+"/en/inbox", nil)
	if err != nil {
		return nil, err
	}
	mohmalSetPageHeaders(req, mohmalBaseURL+"/en")
	req.Header.Set("Cookie", cookie)
	resp, err := HTTPClientNoCookieJar().Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if err := CheckHTTPStatus(resp, "mohmal inbox"); err != nil {
		return nil, err
	}
	return io.ReadAll(resp.Body)
}

/* MohmalGenerate 匿名创建 mohmal 邮箱：首页建会话 → create/random 分配地址 */
func MohmalGenerate() (*CreatedMailbox, error) {
	client := HTTPClientNoCookieJar()

	req, err := http.NewRequest("GET", mohmalBaseURL+"/en", nil)
	if err != nil {
		return nil, fmt.Errorf("mohmal: 创建请求失败: %w", err)
	}
	mohmalSetPageHeaders(req, "")
	resp, err := client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("mohmal: 首页请求失败: %w", err)
	}
	_, _ = io.Copy(io.Discard, resp.Body)
	resp.Body.Close()
	if err := CheckHTTPStatus(resp, "mohmal 首页"); err != nil {
		return nil, err
	}
	cookie := moaktMergeCookies("", resp.Cookies())

	/* 不跟随 302，从响应头收集 connect.sid */
	noRedirect := HTTPClientNoRedirect()
	createReq, err := http.NewRequest("POST", mohmalBaseURL+"/en/create/random", nil)
	if err != nil {
		return nil, fmt.Errorf("mohmal: 创建邮箱请求失败: %w", err)
	}
	mohmalSetPageHeaders(createReq, mohmalBaseURL+"/en")
	if cookie != "" {
		createReq.Header.Set("Cookie", cookie)
	}
	createResp, err := noRedirect.Do(createReq)
	if err != nil {
		return nil, fmt.Errorf("mohmal: 创建邮箱失败: %w", err)
	}
	_, _ = io.Copy(io.Discard, createResp.Body)
	createResp.Body.Close()
	cookie = moaktMergeCookies(cookie, createResp.Cookies())
	if cookie == "" {
		return nil, fmt.Errorf("mohmal: 未获取到会话 Cookie")
	}

	raw, err := mohmalFetchInbox(cookie)
	if err != nil {
		return nil, err
	}
	address := ""
	if m := mohmalAddressRe.FindSubmatch(raw); m != nil {
		address = string(m[1])
	}
	if address == "" {
		return nil, fmt.Errorf("mohmal: 收件箱页未返回邮箱地址")
	}

	tokenBytes, err := json.Marshal(mohmalToken{Cookie: cookie})
	if err != nil {
		return nil, fmt.Errorf("mohmal: 序列化会话票证失败: %w", err)
	}
	return &CreatedMailbox{
		Channel: "mohmal",
		Email:   address,
		Token:   string(tokenBytes),
	}, nil
}

/* MohmalGetEmails 获取 mohmal 邮件列表并逐封拉取正文 */
func MohmalGetEmails(token, email string) ([]NormEmail, error) {
	if token == "" {
		return nil, fmt.Errorf("mohmal: token 为空（缺少会话）")
	}
	var cred mohmalToken
	if err := json.Unmarshal([]byte(token), &cred); err != nil || cred.Cookie == "" {
		return nil, fmt.Errorf("mohmal: token 格式无效: %v", err)
	}
	raw, err := mohmalFetchInbox(cred.Cookie)
	if err != nil {
		return nil, err
	}

	emails := make([]NormEmail, 0, 4)
	for _, m := range mohmalItemRe.FindAllSubmatch(raw, -1) {
		id := string(m[1])
		row := m[2]
		from, subject, date := "", "", ""
		if f := mohmalSubjectRe.FindSubmatch(row); f != nil {
			subject = stripHTMLTags(string(f[1]))
		}
		if f := mohmalTimeRe.FindSubmatch(row); f != nil {
			date = stripHTMLTags(string(f[1]))
		}
		if f := mohmalSenderRe.FindSubmatch(row); f != nil {
			from = stripHTMLTags(string(f[1]))
		}

		bodyHTML, _ := mohmalFetchMessage(cred.Cookie, id)
		flat := map[string]interface{}{
			"id":      id,
			"from":    from,
			"to":      email,
			"subject": subject,
			"body":    bodyHTML,
			"date":    date,
		}
		emails = append(emails, NormalizeMap(flat, email))
	}
	return emails, nil
}

/* mohmalFetchMessage 拉取单封正文 iframe 内容（完整 HTML 邮件体） */
func mohmalFetchMessage(cookie, id string) (string, error) {
	req, err := http.NewRequest("GET", mohmalBaseURL+"/en/message/"+id, nil)
	if err != nil {
		return "", err
	}
	mohmalSetPageHeaders(req, mohmalBaseURL+"/en/inbox")
	req.Header.Set("Cookie", cookie)
	resp, err := HTTPClientNoCookieJar().Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if err := CheckHTTPStatus(resp, "mohmal message"); err != nil {
		return "", err
	}
	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		return "", err
	}
	return string(raw), nil
}

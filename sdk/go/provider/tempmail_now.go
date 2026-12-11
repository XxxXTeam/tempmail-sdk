package provider

import (
	"encoding/json"
	"fmt"
	"io"
	"strings"

	http "github.com/bogdanfinn/fhttp"
)

/*
 * tempmail.now（tempmail.now）临时邮箱渠道。
 * 站点无正式 API：GET /api/temp_email 创建会话并下发 Cookie，后续 GET /fetch_emails
 * 凭 Cookie 读取整个收件箱（正文为 HTML，直接在列表返回）。
 * Cookie 值即读取凭据；使用无 Cookie 罐客户端避免与其他渠道会话串扰。
 */
const tempmailNowBase = "https://tempmail.now"

type tempmailNowCreate struct {
	Email string `json:"email"`
}

type tempmailNowEmail struct {
	ID          int64       `json:"id"`
	FromAddress string      `json:"from_address"`
	Subject     string      `json:"subject"`
	Body        string      `json:"body"`
	ReceivedAt  string      `json:"received_at"`
	Attachments []any       `json:"attachments"`
}

type tempmailNowInbox struct {
	Emails []tempmailNowEmail `json:"emails"`
}

/* tempmailNowCookie 从 Set-Cookie 头提取 name=value 对 */
func tempmailNowCookie(header http.Header) string {
	parts := make([]string, 0, 2)
	for _, line := range header.Values("Set-Cookie") {
		first := strings.TrimSpace(strings.Split(line, ";")[0])
		if first != "" {
			parts = append(parts, first)
		}
	}
	return strings.Join(parts, "; ")
}

/* TempmailNowGenerate 创建 30 分钟会话并保存 Cookie */
func TempmailNowGenerate() (*CreatedMailbox, error) {
	req, err := http.NewRequest("GET", tempmailNowBase+"/api/temp_email?duration=30", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	resp, err := HTTPClientNoCookieJar().Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("tempmail.now generate: %d", resp.StatusCode)
	}
	var out tempmailNowCreate
	if err := json.Unmarshal(body, &out); err != nil {
		return nil, err
	}
	cookie := tempmailNowCookie(resp.Header)
	if out.Email == "" || cookie == "" {
		return nil, fmt.Errorf("tempmail.now: 无效的创建响应")
	}
	return &CreatedMailbox{
		Channel: "tempmail-now",
		Email:   out.Email,
		Token:   cookie,
	}, nil
}

/* TempmailNowGetEmails 凭 Cookie 读取收件箱 */
func TempmailNowGetEmails(token, email string) ([]NormEmail, error) {
	req, err := http.NewRequest("GET", tempmailNowBase+"/fetch_emails", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("Cookie", token)
	resp, err := HTTPClientNoCookieJar().Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("tempmail.now fetch: %d", resp.StatusCode)
	}
	var inbox tempmailNowInbox
	if err := json.Unmarshal(body, &inbox); err != nil {
		return nil, err
	}
	out := make([]NormEmail, 0, len(inbox.Emails))
	for _, m := range inbox.Emails {
		flat := map[string]interface{}{
			"id":          m.ID,
			"from":        m.FromAddress,
			"subject":     m.Subject,
			"body":        m.Body,
			"received_at": m.ReceivedAt,
			"attachments": m.Attachments,
		}
		out = append(out, NormalizeMap(flat, email))
	}
	return out, nil
}

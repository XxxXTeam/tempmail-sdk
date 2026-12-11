package provider

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"strings"

	http "github.com/bogdanfinn/fhttp"
)

/*
 * meowmail（meowmail.in）临时邮箱渠道。
 * 平台流程（官方 /api/v1 索引）：
 *   1. POST /api/v1/inboxes 匿名创建地址（默认 catpost.site，TTL 1 小时）。
 *   2. GET /api/v1/inboxes/{address}/emails 列表（仅摘要）。
 *   3. GET /api/v1/emails/{id} 详情，含 text_body + html_body。
 * 读取端点免密钥，地址本身即凭据。
 */
const meowmailBase = "https://api.meowmail.in/api/v1"

/* meowmailGetJSON 发送 GET 并解析 JSON */
func meowmailGetJSON(path string, out interface{}) error {
	req, err := http.NewRequest("GET", meowmailBase+path, nil)
	if err != nil {
		return err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", getCurrentUA())
	resp, err := HTTPClient().Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		return err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("meowmail: HTTP %d: %s", resp.StatusCode, string(raw[:min(len(raw), 200)]))
	}
	return json.Unmarshal(raw, out)
}

/* MeowmailGenerate 匿名创建 meowmail 邮箱（默认随机域名） */
func MeowmailGenerate() (*CreatedMailbox, error) {
	req, err := http.NewRequest("POST", meowmailBase+"/inboxes", bytes.NewReader([]byte("{}")))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", getCurrentUA())
	resp, err := HTTPClient().Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("meowmail create: HTTP %d: %s", resp.StatusCode, string(raw[:min(len(raw), 200)]))
	}
	var out struct {
		Data struct {
			Address string `json:"address"`
		} `json:"data"`
	}
	if err := json.Unmarshal(raw, &out); err != nil {
		return nil, fmt.Errorf("meowmail: 创建响应解析失败: %w", err)
	}
	if strings.TrimSpace(out.Data.Address) == "" {
		return nil, fmt.Errorf("meowmail: 创建响应缺少地址")
	}
	return &CreatedMailbox{Channel: "meowmail", Email: out.Data.Address}, nil
}

/* MeowmailGetEmails 获取 meowmail 邮件列表并逐封补全正文 */
func MeowmailGetEmails(token, email string) ([]NormEmail, error) {
	address := strings.TrimSpace(email)
	if address == "" {
		return nil, fmt.Errorf("meowmail: 邮箱地址为空")
	}
	var list struct {
		Data []struct {
			ID      string `json:"id"`
			Subject string `json:"subject"`
			Sender  string `json:"sender"`
			Date    string `json:"received_at"`
		} `json:"data"`
	}
	if err := meowmailGetJSON("/inboxes/"+address+"/emails", &list); err != nil {
		return nil, err
	}

	emails := make([]NormEmail, 0, len(list.Data))
	for _, item := range list.Data {
		textBody, htmlBody := "", ""
		/* 详情接口提供 text_body + html_body，单封失败不影响其余 */
		var detail struct {
			Data struct {
				TextBody string `json:"text_body"`
				HTMLBody string `json:"html_body"`
			} `json:"data"`
		}
		if err := meowmailGetJSON("/emails/"+item.ID, &detail); err == nil {
			textBody = detail.Data.TextBody
			htmlBody = detail.Data.HTMLBody
		}
		flat := map[string]interface{}{
			"id":      item.ID,
			"from":    item.Sender,
			"to":      address,
			"subject": item.Subject,
			"body":    textBody,
			"html":    htmlBody,
			"date":    item.Date,
		}
		emails = append(emails, NormalizeMap(flat, email))
	}
	return emails, nil
}

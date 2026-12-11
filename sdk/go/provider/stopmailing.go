package provider

import (
	"encoding/json"
	"fmt"
	"io"
	"strings"

	http "github.com/bogdanfinn/fhttp"
)

/*
 * stopmailing（stopmailing.net）临时邮箱渠道。
 * 平台流程（官方 /developer-guide）：
 *   1. POST /api/emails 匿名创建地址（默认 10 分钟 TTL）。
 *   2. GET /api/emails/{address}/messages 列表，消息摘要已带 text body。
 *   3. GET /api/emails/{address}/messages/{id} 详情，含 body + body_html。
 * 注意：列表接口返回的字符串内存在未转义控制字符（非法 JSON），解析前需净化。
 */
const stopmailingBase = "https://stopmailing.net/api"

/* stopmailingSanitizeJSON 将字符串字面量内的裸控制字符转义，修复服务端非法 JSON */
func stopmailingSanitizeJSON(raw []byte) []byte {
	out := make([]byte, 0, len(raw)+16)
	inString := false
	escaped := false
	for _, b := range raw {
		if inString {
			if escaped {
				escaped = false
				out = append(out, b)
				continue
			}
			switch b {
			case '\\':
				escaped = true
				out = append(out, b)
			case '"':
				inString = false
				out = append(out, b)
			case '\n':
				out = append(out, '\\', 'n')
			case '\r':
				out = append(out, '\\', 'r')
			case '\t':
				out = append(out, '\\', 't')
			default:
				out = append(out, b)
			}
			continue
		}
		if b == '"' {
			inString = true
		}
		out = append(out, b)
	}
	return out
}

/* stopmailingGet 发送 GET 并返回净化后的 JSON 字节 */
func stopmailingGet(path string) ([]byte, error) {
	req, err := http.NewRequest("GET", stopmailingBase+path, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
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
		return nil, fmt.Errorf("stopmailing: HTTP %d: %s", resp.StatusCode, string(raw[:min(len(raw), 200)]))
	}
	return stopmailingSanitizeJSON(raw), nil
}

/* StopmailingGenerate 创建 stopmailing 邮箱：地址本身即读取凭据 */
func StopmailingGenerate() (*CreatedMailbox, error) {
	req, err := http.NewRequest("POST", stopmailingBase+"/emails", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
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
		return nil, fmt.Errorf("stopmailing create: HTTP %d: %s", resp.StatusCode, string(raw[:min(len(raw), 200)]))
	}
	var out struct {
		Email struct {
			Address string `json:"address"`
		} `json:"email"`
	}
	if err := json.Unmarshal(raw, &out); err != nil {
		return nil, fmt.Errorf("stopmailing: 创建响应解析失败: %w", err)
	}
	if strings.TrimSpace(out.Email.Address) == "" {
		return nil, fmt.Errorf("stopmailing: 创建响应缺少地址")
	}
	return &CreatedMailbox{Channel: "stopmailing", Email: out.Email.Address}, nil
}

/* StopmailingGetEmails 获取 stopmailing 邮件列表并逐封补全正文 */
func StopmailingGetEmails(token, email string) ([]NormEmail, error) {
	address := strings.TrimSpace(email)
	if address == "" {
		return nil, fmt.Errorf("stopmailing: 邮箱地址为空")
	}
	raw, err := stopmailingGet("/emails/" + address + "/messages")
	if err != nil {
		return nil, err
	}
	var list struct {
		Count    int `json:"count"`
		Messages []struct {
			ID      string `json:"id"`
			From    string `json:"from"`
			To      string `json:"to"`
			Subject string `json:"subject"`
			Body    string `json:"body"`
			Date    string `json:"date"`
		} `json:"messages"`
	}
	if err := json.Unmarshal(raw, &list); err != nil {
		return nil, fmt.Errorf("stopmailing: 列表解析失败: %w", err)
	}

	emails := make([]NormEmail, 0, len(list.Messages))
	for _, item := range list.Messages {
		bodyText := item.Body
		bodyHTML := ""
		/* 详情接口提供 text + html 双版本，单封失败不影响其余 */
		if detail, derr := stopmailingGet("/emails/" + address + "/messages/" + item.ID); derr == nil {
			var d struct {
				Body     string `json:"body"`
				BodyHTML string `json:"body_html"`
			}
			if json.Unmarshal(detail, &d) == nil {
				if strings.TrimSpace(d.Body) != "" {
					bodyText = d.Body
				}
				bodyHTML = d.BodyHTML
			}
		}
		flat := map[string]interface{}{
			"id":      item.ID,
			"from":    item.From,
			"to":      item.To,
			"subject": item.Subject,
			"body":    bodyText,
			"html":    bodyHTML,
			"date":    item.Date,
		}
		emails = append(emails, NormalizeMap(flat, email))
	}
	return emails, nil
}

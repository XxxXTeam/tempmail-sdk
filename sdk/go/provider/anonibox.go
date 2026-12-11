package provider

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/url"
	"strings"

	http "github.com/bogdanfinn/fhttp"
)

/*
 * anonibox（anonibox.com）临时邮箱渠道。
 * 平台流程（官方 /api-docs）：
 *   1. POST /api/inbox 匿名创建地址，返回 address + Bearer token（24h TTL）。
 *   2. GET /api/inbox/{address}/messages 列表（含 otp 摘要）。
 *   3. GET /api/inbox/{address}/messages/{id} 详情，含净化后的 text + html。
 * 读取凭据为创建时返回的 token。
 *
 * 坑：anonibox.com 对所有请求 307 重定向到 www.anonibox.com；
 * 跟随跨子域重定向会丢失 Authorization 头导致 401，因此这里直接请求 www 主机。
 * 地址进路径段必须 URL 编码（@ → %40）。
 */
const anoniboxBase = "https://www.anonibox.com/api"

/* anoniboxRequest 统一请求并返回原始响应体 */
func anoniboxRequest(method, path, body, token string) ([]byte, error) {
	var reader io.Reader
	if body != "" {
		reader = bytes.NewReader([]byte(body))
	}
	req, err := http.NewRequest(method, anoniboxBase+path, reader)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", getCurrentUA())
	if body != "" {
		req.Header.Set("Content-Type", "application/json")
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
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
		return nil, fmt.Errorf("anonibox: HTTP %d: %s", resp.StatusCode, string(raw[:min(len(raw), 200)]))
	}
	return raw, nil
}

/* anoniboxEncodeAddress 地址进入路径前 URL 编码 */
func anoniboxEncodeAddress(address string) string {
	return url.PathEscape(address)
}

/* AnoniboxGenerate 匿名创建 anonibox 邮箱（24h TTL） */
func AnoniboxGenerate() (*CreatedMailbox, error) {
	raw, err := anoniboxRequest("POST", "/inbox", "{}", "")
	if err != nil {
		return nil, err
	}
	var out struct {
		Address string `json:"address"`
		Token   string `json:"token"`
	}
	if err := json.Unmarshal(raw, &out); err != nil {
		return nil, fmt.Errorf("anonibox: 创建响应解析失败: %w", err)
	}
	if strings.TrimSpace(out.Address) == "" || strings.TrimSpace(out.Token) == "" {
		return nil, fmt.Errorf("anonibox: 创建响应缺少 address 或 token")
	}
	return &CreatedMailbox{Channel: "anonibox", Email: out.Address, Token: out.Token}, nil
}

/* AnoniboxGetEmails 获取 anonibox 邮件列表并逐封拉取完整正文 */
func AnoniboxGetEmails(token, email string) ([]NormEmail, error) {
	address := strings.TrimSpace(email)
	if address == "" {
		return nil, fmt.Errorf("anonibox: 邮箱地址为空")
	}
	if strings.TrimSpace(token) == "" {
		return nil, fmt.Errorf("anonibox: token 缺失")
	}
	enc := anoniboxEncodeAddress(address)
	var list struct {
		Messages []struct {
			ID      string `json:"id"`
			From    string `json:"from"`
			Subject string `json:"subject"`
			Date    string `json:"receivedAt"`
		} `json:"messages"`
	}
	listRaw, err := anoniboxRequest("GET", "/inbox/"+enc+"/messages", "", token)
	if err != nil {
		return nil, err
	}
	if err := json.Unmarshal(listRaw, &list); err != nil {
		return nil, fmt.Errorf("anonibox: 列表响应解析失败: %w", err)
	}

	emails := make([]NormEmail, 0, len(list.Messages))
	for _, item := range list.Messages {
		/* 详情提供净化后的 text + html，单封失败不影响其余 */
		var detail struct {
			HTML string `json:"html"`
			Text string `json:"text"`
		}
		if dRaw, dErr := anoniboxRequest("GET", "/inbox/"+enc+"/messages/"+item.ID, "", token); dErr == nil {
			_ = json.Unmarshal(dRaw, &detail)
		}
		emails = append(emails, NormEmail{
			ID:      item.ID,
			From:    item.From,
			To:      address,
			Subject: item.Subject,
			Text:    detail.Text,
			HTML:    detail.HTML,
			Date:    item.Date,
		})
	}
	return emails, nil
}

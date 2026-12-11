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
 * imail（imail.us.cc）临时邮箱渠道。
 * POST /v1/inbox 匿名创建并返回 access_token，读取时以 ?token= 鉴权；
 * 消息列表带 full=1 直接返回 text/html 正文。
 * 服务同时支持 rerouter.online / agpm.eu.cc / indev.eu.cc 等域名。
 */
const imailBase = "https://imail.us.cc/v1"

type imailCreateResponse struct {
	Address     string `json:"address"`
	AccessToken string `json:"access_token"`
}

type imailMessageItem struct {
	ID          string        `json:"id"`
	From        string        `json:"from"`
	FromName    string        `json:"from_name"`
	Subject     string        `json:"subject"`
	Text        string        `json:"text"`
	HTML        string        `json:"html"`
	ReceivedAt  string        `json:"received_at"`
	Attachments []interface{} `json:"attachments"`
}

type imailMessagesResponse struct {
	Messages []imailMessageItem `json:"messages"`
}

/* ImailGenerate 创建邮箱，可选在服务支持的指定域名上生成 */
func ImailGenerate(domain string) (*CreatedMailbox, error) {
	payload := map[string]interface{}{}
	if domain != "" {
		payload["domain"] = domain
	}
	reqBody, _ := json.Marshal(payload)
	req, err := http.NewRequest("POST", imailBase+"/inbox", bytes.NewReader(reqBody))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json")
	resp, err := HTTPClient().Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("imail generate: %d", resp.StatusCode)
	}
	var out imailCreateResponse
	if err := json.Unmarshal(body, &out); err != nil {
		return nil, err
	}
	if out.Address == "" || out.AccessToken == "" {
		return nil, fmt.Errorf("imail: 无效的创建响应")
	}
	return &CreatedMailbox{
		Channel: "imail-us-cc",
		Email:   out.Address,
		Token:   out.AccessToken,
	}, nil
}

/* ImailGetEmails 以 full=1 读取邮件列表（含正文） */
func ImailGetEmails(token, email string) ([]NormEmail, error) {
	endpoint := fmt.Sprintf("%s/inbox/%s/messages?full=1&token=%s",
		imailBase, url.PathEscape(email), url.QueryEscape(token))
	req, err := http.NewRequest("GET", endpoint, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	resp, err := HTTPClient().Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("imail messages: %d", resp.StatusCode)
	}
	var out imailMessagesResponse
	if err := json.Unmarshal(body, &out); err != nil {
		return nil, err
	}
	emails := make([]NormEmail, 0, len(out.Messages))
	for _, m := range out.Messages {
		from := m.From
		if from == "" {
			from = m.FromName
		}
		flat := map[string]interface{}{
			"id":          m.ID,
			"from":        from,
			"subject":     m.Subject,
			"text":        m.Text,
			"html":        m.HTML,
			"received_at": m.ReceivedAt,
			"attachments": m.Attachments,
		}
		emails = append(emails, NormalizeMap(flat, email))
	}
	return emails, nil
}

/* ImailDomainSupported 判断域名是否在服务公开域名池内 */
func ImailDomainSupported(domain string) bool {
	switch strings.ToLower(strings.TrimSpace(domain)) {
	case "imail.us.cc", "rerouter.online", "agpm.eu.cc", "indev.eu.cc":
		return true
	}
	return false
}

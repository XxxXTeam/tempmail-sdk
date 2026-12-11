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
 * yelmail（yelmail.com）临时邮箱渠道。
 * 匿名 POST /inboxes 即得地址与一次性 token，token 通过 X-Inbox-Token 头读取该收件箱；
 * 列表只返回摘要，正文需逐封 GET /messages/{id}。
 */
const yelmailBase = "https://yelmail.com/api/v1"

type yelmailInbox struct {
	ID        string `json:"id"`
	Address   string `json:"address"`
	ExpiresAt string `json:"expiresAt"`
}

type yelmailCreateResponse struct {
	Data struct {
		Inbox yelmailInbox `json:"inbox"`
		Token string       `json:"token"`
	} `json:"data"`
}

type yelmailMessageItem struct {
	ID string `json:"id"`
}

type yelmailMessagesResponse struct {
	Data struct {
		Items []yelmailMessageItem `json:"items"`
	} `json:"data"`
}

/* YelmailGenerate 匿名创建收件箱，token 以 "inboxID|token" 形式保存 */
func YelmailGenerate() (*CreatedMailbox, error) {
	req, err := http.NewRequest("POST", yelmailBase+"/inboxes", bytes.NewReader([]byte("{}")))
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
		return nil, fmt.Errorf("yelmail generate: %d", resp.StatusCode)
	}
	var out yelmailCreateResponse
	if err := json.Unmarshal(body, &out); err != nil {
		return nil, err
	}
	if out.Data.Inbox.Address == "" || out.Data.Token == "" {
		return nil, fmt.Errorf("yelmail: 无效的创建响应")
	}
	return &CreatedMailbox{
		Channel:   "yelmail",
		Email:     out.Data.Inbox.Address,
		Token:     out.Data.Inbox.ID + "|" + out.Data.Token,
		ExpiresAt: out.Data.Inbox.ExpiresAt,
	}, nil
}

/* yelmailMessageDetail 拉取单封邮件详情并扁平化为归一化输入 */
func yelmailMessageDetail(inboxID, token, messageID string) (map[string]interface{}, error) {
	req, err := http.NewRequest("GET", yelmailBase+"/messages/"+messageID, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("X-Inbox-Token", token)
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
		return nil, fmt.Errorf("yelmail message: %d", resp.StatusCode)
	}
	var out struct {
		Data map[string]interface{} `json:"data"`
	}
	if err := json.Unmarshal(body, &out); err != nil {
		return nil, err
	}
	raw := out.Data
	if raw == nil {
		return nil, fmt.Errorf("yelmail: 无效的邮件响应")
	}
	flat := map[string]interface{}{
		"id":          raw["id"],
		"subject":     raw["subject"],
		"text":        raw["text"],
		"html":        raw["html"],
		"received_at": raw["receivedAt"],
		"attachments": raw["attachments"],
	}
	if from, ok := raw["from"].(map[string]interface{}); ok {
		flat["from"] = from["address"]
	}
	return flat, nil
}

/* YelmailGetEmails 读取收件箱列表并逐封拉取正文 */
func YelmailGetEmails(token, email string) ([]NormEmail, error) {
	parts := strings.SplitN(token, "|", 2)
	if len(parts) != 2 || parts[0] == "" || parts[1] == "" {
		return nil, fmt.Errorf("yelmail: 无效的会话令牌")
	}
	inboxID, inboxToken := parts[0], parts[1]

	req, err := http.NewRequest("GET", yelmailBase+"/inboxes/"+inboxID+"/messages", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("X-Inbox-Token", inboxToken)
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
		return nil, fmt.Errorf("yelmail messages: %d", resp.StatusCode)
	}
	var list yelmailMessagesResponse
	if err := json.Unmarshal(body, &list); err != nil {
		return nil, err
	}
	out := make([]NormEmail, 0, len(list.Data.Items))
	for _, item := range list.Data.Items {
		flat, err := yelmailMessageDetail(inboxID, inboxToken, item.ID)
		if err != nil {
			continue
		}
		out = append(out, NormalizeMap(flat, email))
	}
	return out, nil
}

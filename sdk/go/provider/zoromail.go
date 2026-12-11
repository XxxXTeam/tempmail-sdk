package provider

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"

	http "github.com/bogdanfinn/fhttp"
)

/*
 * zoromail（zoromail.com）临时邮箱渠道。
 * 会话式 JSON API：POST api.php 携带 op 操作码，创建返回 Bearer 令牌，
 * 读列表用 op=inbox，读正文用 op=message；需带 Origin/Referer 通过站点来源校验。
 */
const zoroMailBase = "https://zoromail.com/api.php"

func zoroMailCall(payload map[string]interface{}, token string) (map[string]interface{}, error) {
	reqBody, _ := json.Marshal(payload)
	req, err := http.NewRequest("POST", zoroMailBase, bytes.NewReader(reqBody))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json")
	req.Header.Set("Origin", "https://zoromail.com")
	req.Header.Set("Referer", "https://zoromail.com/")
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := HTTPClient().Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, err
	}
	var out map[string]interface{}
	if err := json.Unmarshal(body, &out); err != nil {
		return nil, err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("zoromail: HTTP %d", resp.StatusCode)
	}
	if ok, _ := out["ok"].(bool); !ok {
		return nil, fmt.Errorf("zoromail: 服务返回失败")
	}
	return out, nil
}

/* ZoroMailGenerate 创建邮箱，返回的 token 即后续读取凭据 */
func ZoroMailGenerate() (*CreatedMailbox, error) {
	out, err := zoroMailCall(map[string]interface{}{"op": "generate"}, "")
	if err != nil {
		return nil, err
	}
	email, _ := out["email"].(string)
	token, _ := out["token"].(string)
	if email == "" || token == "" {
		return nil, fmt.Errorf("zoromail: 无效的创建响应")
	}
	return &CreatedMailbox{
		Channel:   "zoromail",
		Email:     email,
		Token:     token,
		ExpiresAt: out["expires_at"],
	}, nil
}

/* ZoroMailGetEmails 读取邮件列表并逐封拉取正文 */
func ZoroMailGetEmails(token, email string) ([]NormEmail, error) {
	out, err := zoroMailCall(map[string]interface{}{"op": "inbox"}, token)
	if err != nil {
		return nil, err
	}
	rows, _ := out["messages"].([]interface{})
	result := make([]NormEmail, 0, len(rows))
	for _, row := range rows {
		item, ok := row.(map[string]interface{})
		if !ok {
			continue
		}
		id, ok := item["id"].(float64)
		if !ok {
			continue
		}
		detail, err := zoroMailCall(map[string]interface{}{
			"op": "message",
			"id": int64(id),
		}, token)
		if err != nil {
			continue
		}
		flat := map[string]interface{}{
			"id":          detail["id"],
			"from":        detail["from"],
			"subject":     detail["subject"],
			"text":        detail["body_text"],
			"html":        detail["body_html"],
			"received_at": detail["received_at"],
			"attachments": detail["attachments"],
		}
		result = append(result, NormalizeMap(flat, email))
	}
	return result, nil
}

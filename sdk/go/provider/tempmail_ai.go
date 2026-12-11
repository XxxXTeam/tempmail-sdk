package provider

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"

	http "github.com/bogdanfinn/fhttp"
)

/*
 * tempmail.ai（tempmail.ai）临时邮箱渠道。
 * 匿名 POST /accounts 创建邮箱与密码，POST /token 换取 Bearer 令牌，
 * GET /messages 列摘要、GET /messages/{id} 取正文（含 text/html 与附件）。
 */
const tempmailAiBase = "https://www.tempmail.ai/api/v1"

type tempmailAiAccount struct {
	Address   string `json:"address"`
	Password  string `json:"password"`
	ExpiresAt string `json:"expires_at"`
}

type tempmailAiToken struct {
	Token string `json:"token"`
}

type tempmailAiMessageItem struct {
	ID string `json:"id"`
}

type tempmailAiMessagesResponse struct {
	Items []tempmailAiMessageItem `json:"items"`
}

/* TempmailAiGenerate 创建邮箱并换取读取令牌 */
func TempmailAiGenerate() (*CreatedMailbox, error) {
	req, err := http.NewRequest("POST", tempmailAiBase+"/accounts", bytes.NewReader([]byte("{}")))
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
		return nil, fmt.Errorf("tempmail.ai generate: %d", resp.StatusCode)
	}
	var account tempmailAiAccount
	if err := json.Unmarshal(body, &account); err != nil {
		return nil, err
	}
	if account.Address == "" || account.Password == "" {
		return nil, fmt.Errorf("tempmail.ai: 无效的创建响应")
	}

	tokenBody, _ := json.Marshal(map[string]string{
		"address":  account.Address,
		"password": account.Password,
	})
	tokenReq, err := http.NewRequest("POST", tempmailAiBase+"/token", bytes.NewReader(tokenBody))
	if err != nil {
		return nil, err
	}
	tokenReq.Header.Set("Content-Type", "application/json")
	tokenReq.Header.Set("Accept", "application/json")
	tokenResp, err := HTTPClient().Do(tokenReq)
	if err != nil {
		return nil, err
	}
	defer tokenResp.Body.Close()
	tokenRaw, err := io.ReadAll(tokenResp.Body)
	if err != nil {
		return nil, err
	}
	if tokenResp.StatusCode < 200 || tokenResp.StatusCode >= 300 {
		return nil, fmt.Errorf("tempmail.ai token: %d", tokenResp.StatusCode)
	}
	var tok tempmailAiToken
	if err := json.Unmarshal(tokenRaw, &tok); err != nil {
		return nil, err
	}
	if tok.Token == "" {
		return nil, fmt.Errorf("tempmail.ai: 未获取到令牌")
	}
	return &CreatedMailbox{
		Channel:   "tempmail-ai",
		Email:     account.Address,
		Token:     tok.Token,
		ExpiresAt: account.ExpiresAt,
	}, nil
}

/* tempmailAiMessageDetail 拉取单封邮件正文 */
func tempmailAiMessageDetail(token, messageID string) (map[string]interface{}, error) {
	req, err := http.NewRequest("GET", tempmailAiBase+"/messages/"+messageID, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("Authorization", "Bearer "+token)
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
		return nil, fmt.Errorf("tempmail.ai message: %d", resp.StatusCode)
	}
	var raw map[string]interface{}
	if err := json.Unmarshal(body, &raw); err != nil {
		return nil, err
	}
	return raw, nil
}

/* TempmailAiGetEmails 读取邮件列表并逐封拉取正文 */
func TempmailAiGetEmails(token, email string) ([]NormEmail, error) {
	req, err := http.NewRequest("GET", tempmailAiBase+"/messages", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("Authorization", "Bearer "+token)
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
		return nil, fmt.Errorf("tempmail.ai messages: %d", resp.StatusCode)
	}
	var list tempmailAiMessagesResponse
	if err := json.Unmarshal(body, &list); err != nil {
		return nil, err
	}
	out := make([]NormEmail, 0, len(list.Items))
	for _, item := range list.Items {
		raw, err := tempmailAiMessageDetail(token, item.ID)
		if err != nil {
			continue
		}
		flat := map[string]interface{}{
			"id":          raw["id"],
			"from":        raw["from"],
			"subject":     raw["subject"],
			"text":        raw["text"],
			"html":        raw["html"],
			"created_at":  raw["created_at"],
			"attachments": raw["attachments"],
		}
		out = append(out, NormalizeMap(flat, email))
	}
	return out, nil
}

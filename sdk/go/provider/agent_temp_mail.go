package provider

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"

	http "github.com/bogdanfinn/fhttp"
)

/*
 * agent-temp-mail（agent-temp-mail.com）临时邮箱渠道。
 * POST /v1/bootstrap 返回永久地址与 Ed25519 私钥（PKCS8 base64url），
 * 私钥作为 Bearer 令牌调用 /v1/easy 工具接口读取邮件；正文只提供纯文本。
 */
const agentTempMailBase = "https://agent-temp-mail.com"

type agentTempMailBootstrap struct {
	Address         string `json:"address"`
	PrivateKeyPkcs8 string `json:"private_key_pkcs8"`
}

/* agentTempMailEasy 调用 /v1/easy 工具接口并返回 result 原始 JSON */
func agentTempMailEasy(token string, payload map[string]interface{}) (json.RawMessage, error) {
	reqBody, _ := json.Marshal(payload)
	req, err := http.NewRequest("POST", agentTempMailBase+"/v1/easy", bytes.NewReader(reqBody))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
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
		return nil, fmt.Errorf("agent-temp-mail: HTTP %d", resp.StatusCode)
	}
	var out struct {
		Result json.RawMessage `json:"result"`
	}
	if err := json.Unmarshal(body, &out); err != nil {
		return nil, err
	}
	if len(out.Result) == 0 {
		return nil, fmt.Errorf("agent-temp-mail: 无效的响应")
	}
	return out.Result, nil
}

/* AgentTempMailGenerate 生成密钥派生地址，私钥即读取凭据 */
func AgentTempMailGenerate() (*CreatedMailbox, error) {
	req, err := http.NewRequest("POST", agentTempMailBase+"/v1/bootstrap", bytes.NewReader([]byte("{}")))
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
		return nil, fmt.Errorf("agent-temp-mail generate: %d", resp.StatusCode)
	}
	var out agentTempMailBootstrap
	if err := json.Unmarshal(body, &out); err != nil {
		return nil, err
	}
	if out.Address == "" || out.PrivateKeyPkcs8 == "" {
		return nil, fmt.Errorf("agent-temp-mail: 无效的创建响应")
	}
	return &CreatedMailbox{
		Channel: "agent-temp-mail",
		Email:   out.Address,
		Token:   out.PrivateKeyPkcs8,
	}, nil
}

/* AgentTempMailGetEmails 列出消息元数据并逐封读取正文 */
func AgentTempMailGetEmails(token, email string) ([]NormEmail, error) {
	result, err := agentTempMailEasy(token, map[string]interface{}{
		"tool":      "list_messages",
		"arguments": map[string]interface{}{},
	})
	if err != nil {
		return nil, err
	}
	var page struct {
		Messages []struct {
			ID string `json:"id"`
		} `json:"messages"`
	}
	if err := json.Unmarshal(result, &page); err != nil {
		return nil, err
	}
	out := make([]NormEmail, 0, len(page.Messages))
	for _, msg := range page.Messages {
		detail, err := agentTempMailEasy(token, map[string]interface{}{
			"tool": "get_message",
			"arguments": map[string]interface{}{
				"message_id": msg.ID,
			},
		})
		if err != nil {
			continue
		}
		var raw map[string]interface{}
		if err := json.Unmarshal(detail, &raw); err != nil {
			continue
		}
		flat := map[string]interface{}{
			"id":          raw["id"],
			"from":        raw["sender"],
			"subject":     raw["subject"],
			"text":        raw["text"],
			"received_at": raw["received_at"],
		}
		out = append(out, NormalizeMap(flat, email))
	}
	return out, nil
}

package provider

import (
	"bytes"
	"encoding/json"
	"fmt"
	"html"
	"io"
	"math/rand"
	"regexp"
	"strings"
	"time"

	http "github.com/bogdanfinn/fhttp"
)

/*
 * livewire2 引擎：txen.de 与 burnermailbox.com 共用的 Laravel Livewire 组件协议。
 * 平台流程：
 *   1. GET base          → 组件1（x-data 含 "in_app: true"）的 wire:initial-data
 *                          提供 fingerprint + serverMemo（含 domains）+ CSRF（hidden input）。
 *   2. POST actions      syncInput user + callMethod setDomain。
 *   3. POST actions      callMethod create 建箱。
 *   4. GET mailbox       → 组件2（x-data 含 "id: 0"）的 wire:initial-data
 *                          （div 或 main 标签均可承载）。
 *   5. POST actions      fireEvent syncEmail [email]。
 *   6. POST app          fireEvent syncEmail + fetchMessages → 初始 messages，
 *                          合并响应 serverMemo 后作为后续轮询凭据。
 *   收信：POST app fireEvent fetchMessages → serverMemo.data.messages，
 *         每项 {id,date,subject,sender_email,content}，content 即完整 HTML 正文。
 *
 * 协议坑：
 *   - wire:initial-data 是 HTML 属性内的 JSON，属性值中的引号转义为 &quot;，
 *     必须先 HTML 反转义再解析。
 *   - 服务端对 fingerprint/serverMemo 的 JSON 键序敏感（键序变化触发 500），
 *     必须用保序 JSON（见 ordjson.go）保持页面提取时的字节序。
 *   - 每次 POST 必须带 x-csrf-token 与 x-livewire: true 头。
 *   - 组件1 的 memo 在步骤 2/3 间需用响应的 data/checksum/htmlHash 滚动合并。
 *   - 全程使用浏览器 UA。
 */

const livewire2UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"

/* livewire2Site 单站点 URL 集与标签 */
type livewire2Site struct {
	Label   string `json:"-"`
	Base    string `json:"base"`
	Actions string `json:"actions"`
	App     string `json:"app"`
	Mailbox string `json:"mailbox"`
}

/* livewire2Session 轮询所需的会话凭据（保序 JSON 序列化后存入 token） */
type livewire2Session struct {
	Site        *livewire2Site `json:"site"`
	CSRF        string         `json:"csrf"`
	Fingerprint *ordVal        `json:"fingerprint"`
	ServerMemo  *ordVal        `json:"serverMemo"`
	Email       string         `json:"email"`
}

var (
	livewire2InitialDataRe = regexp.MustCompile(`wire:initial-data="([^"]*)"`)
	livewire2InputTagRe    = regexp.MustCompile(`<input[^>]*>`)
	livewire2HiddenRe      = regexp.MustCompile(`type=(?:"hidden"|'hidden')`)
	livewire2ValueRe       = regexp.MustCompile(`value="([^"]*)"`)
	livewire2RandSrc       = rand.New(rand.NewSource(time.Now().UnixNano()))
)

/* livewire2FindCSRF 提取首个 hidden input 的 value */
func livewire2FindCSRF(page string) (string, error) {
	for _, tag := range livewire2InputTagRe.FindAllString(page, -1) {
		if livewire2HiddenRe.MatchString(tag) {
			if m := livewire2ValueRe.FindStringSubmatch(tag); m != nil {
				return html.UnescapeString(m[1]), nil
			}
		}
	}
	return "", fmt.Errorf("livewire2: 页面缺少 CSRF token")
}

/* livewire2FindComponent 按 x-data 标记提取组件 wire:initial-data（div 或 main）。
 * 属性顺序不固定（x-data 可能在 wire:initial-data 之后），故扫描整个开标签。 */
func livewire2FindComponent(page, marker string) (string, error) {
	for i := 0; i < len(page); {
		lt := strings.Index(page[i:], "<")
		if lt < 0 {
			break
		}
		pos := i + lt
		rest := page[pos:]
		isDiv := strings.HasPrefix(rest, "<div") && (len(rest) > 4 && (rest[4] == ' ' || rest[4] == '>' || rest[4] == '\t' || rest[4] == '\n' || rest[4] == '\r'))
		isMain := strings.HasPrefix(rest, "<main") && (len(rest) > 5 && (rest[5] == ' ' || rest[5] == '>' || rest[5] == '\t' || rest[5] == '\n' || rest[5] == '\r'))
		if !isDiv && !isMain {
			i = pos + 1
			continue
		}
		/* 引号感知地找到开标签结束的 >，属性值内的 > 不截断 */
		end := -1
		var quote byte
		for j := pos + 1; j < len(page); j++ {
			c := page[j]
			if quote != 0 {
				if c == quote {
					quote = 0
				}
				continue
			}
			if c == '"' || c == '\'' {
				quote = c
				continue
			}
			if c == '>' {
				end = j
				break
			}
		}
		if end < 0 {
			break
		}
		tag := page[pos : end+1]
		i = end + 1
		if strings.Contains(tag, "wire:initial-data") && strings.Contains(tag, "x-data") && strings.Contains(tag, marker) {
			if m := livewire2InitialDataRe.FindStringSubmatch(tag); m != nil {
				return html.UnescapeString(m[1]), nil
			}
		}
	}
	return "", fmt.Errorf("livewire2: 页面缺少 x-data 含 %q 的组件", marker)
}

/* livewire2Post 调用 Livewire update 端点（payload 为保序 JSON 字节） */
func livewire2Post(site *livewire2Site, url string, payload []byte, csrf string) ([]byte, error) {
	req, err := http.NewRequest("POST", url, bytes.NewReader(payload))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "text/html, application/json")
	req.Header.Set("User-Agent", livewire2UA)
	req.Header.Set("X-CSRF-TOKEN", csrf)
	req.Header.Set("X-Livewire", "true")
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
		return nil, fmt.Errorf("livewire2(%s): HTTP %d: %s", site.Label, resp.StatusCode, string(raw[:min(len(raw), 120)]))
	}
	return raw, nil
}

/* livewire2MergeMemo 用响应 serverMemo 滚动合并 data/htmlHash/checksum（保序） */
func livewire2MergeMemo(memo, resp *ordVal) {
	rm := livewire2OrdGet(resp, "serverMemo")
	if rm == nil || rm.kind != 'o' {
		return
	}
	if rd := livewire2OrdGet(rm, "data"); rd != nil && rd.kind == 'o' {
		md := livewire2OrdGet(memo, "data")
		if md == nil || md.kind != 'o' {
			md = &ordVal{kind: 'o'}
			livewire2OrdSet(memo, "data", md)
		}
		for i, k := range rd.keys {
			livewire2OrdSet(md, k, rd.vals[i])
		}
	}
	for _, k := range []string{"checksum", "htmlHash"} {
		if v := livewire2OrdGet(rm, k); v != nil {
			livewire2OrdSet(memo, k, v)
		}
	}
}

/* livewire2Updates 构造 updates 数组（保序标量拼接） */
func livewire2Updates(items ...string) *ordVal {
	arr := &ordVal{kind: 'a'}
	for _, item := range items {
		v, err := livewire2OrdParse([]byte(item))
		if err != nil {
			continue
		}
		arr.vals = append(arr.vals, v)
	}
	return arr
}

/* livewire2RandID 生成 4 位随机小写字母数字 id */
func livewire2RandID() string {
	const chars = "abcdefghijklmnopqrstuvwxyz0123456789"
	b := make([]byte, 4)
	for i := range b {
		b[i] = chars[livewire2RandSrc.Intn(len(chars))]
	}
	return string(b)
}

/* livewire2SyncInput 构造 syncInput update */
func livewire2SyncInput(value string) string {
	vb, _ := json.Marshal(value)
	return `{"type":"syncInput","payload":{"id":"` + livewire2RandID() + `","name":"user","value":` + string(vb) + `}}`
}

func livewire2CallMethod(method string, paramsJSON ...string) string {
	return `{"type":"callMethod","payload":{"id":"` + livewire2RandID() + `","method":"` + method + `","params":[` + strings.Join(paramsJSON, ",") + `]}}`
}

func livewire2FireEvent(event string, paramsJSON ...string) string {
	return `{"type":"fireEvent","payload":{"id":"` + livewire2RandID() + `","event":"` + event + `","params":[` + strings.Join(paramsJSON, ",") + `]}}`
}

/* livewire2Generate 通用建箱流程 */
func livewire2Generate(site *livewire2Site, domain string) (*CreatedMailbox, error) {
	page, err := livewire2GetPage(site.Base, "")
	if err != nil {
		return nil, err
	}
	csrf, err := livewire2FindCSRF(page)
	if err != nil {
		return nil, err
	}
	comp1Raw, err := livewire2FindComponent(page, "in_app: true")
	if err != nil {
		return nil, err
	}
	comp1, err := livewire2OrdParse([]byte(comp1Raw))
	if err != nil {
		return nil, fmt.Errorf("livewire2(%s): 组件1解析失败: %w", site.Label, err)
	}
	fingerprint := livewire2OrdGet(comp1, "fingerprint")
	memo1 := livewire2OrdGet(comp1, "serverMemo")

	/* 域名选择 */
	local := livewire2RandomLocal()
	if domain == "" {
		if data := livewire2OrdGet(memo1, "data"); data != nil {
			if domains := livewire2OrdGet(data, "domains"); domains != nil && domains.kind == 'a' && len(domains.vals) > 0 {
				domain, _ = livewire2OrdScalar(domains.vals[0])
			}
		}
	}
	if domain == "" {
		return nil, fmt.Errorf("livewire2(%s): 无可用域名", site.Label)
	}

	/* 步骤2：syncInput user + setDomain */
	payload := &ordVal{kind: 'o',
		keys: []string{"fingerprint", "serverMemo", "updates"},
		vals: []*ordVal{fingerprint, memo1, livewire2Updates(
			livewire2SyncInput(local),
			livewire2CallMethod("setDomain", `"`+domain+`"`),
		)}}
	raw, err := livewire2Post(site, site.Actions, livewire2OrdSerialize(payload), csrf)
	if err != nil {
		return nil, fmt.Errorf("步骤2: %w", err)
	}
	resp1, err := livewire2OrdParse(raw)
	if err != nil {
		return nil, fmt.Errorf("livewire2(%s): 步骤2响应解析失败: %w", site.Label, err)
	}
	livewire2MergeMemo(memo1, resp1)

	/* 步骤3：create */
	payload.vals[2] = livewire2Updates(livewire2CallMethod("create"))
	raw, err = livewire2Post(site, site.Actions, livewire2OrdSerialize(payload), csrf)
	if err != nil {
		return nil, fmt.Errorf("步骤3: %w", err)
	}
	resp2, err := livewire2OrdParse(raw)
	if err != nil {
		return nil, fmt.Errorf("livewire2(%s): 步骤3响应解析失败: %w", site.Label, err)
	}
	/* 站点每日限额等错误通过 effects.dispatches 报告 */
	if effects := livewire2OrdGet(resp2, "effects"); effects != nil {
		if dispatches := livewire2OrdGet(effects, "dispatches"); dispatches != nil && dispatches.kind == 'a' && len(dispatches.vals) > 0 {
			if d := livewire2OrdGet(dispatches.vals[0], "data"); d != nil {
				if t, ok := livewire2OrdScalar(livewire2OrdGet(d, "type")); ok && t == "error" {
					msg, _ := livewire2OrdScalar(livewire2OrdGet(d, "message"))
					return nil, fmt.Errorf("livewire2(%s): 创建失败: %s", site.Label, msg)
				}
			}
		}
	}
	livewire2MergeMemo(memo1, resp2)

	email := local + "@" + domain

	/* 步骤4：mailbox 页组件2 */
	mailboxPage, err := livewire2GetPage(site.Mailbox, site.Base)
	if err != nil {
		return nil, err
	}
	comp2Raw, err := livewire2FindComponent(mailboxPage, "id: 0")
	if err != nil {
		return nil, err
	}
	comp2, err := livewire2OrdParse([]byte(comp2Raw))
	if err != nil {
		return nil, fmt.Errorf("livewire2(%s): 组件2解析失败: %w", site.Label, err)
	}
	fingerprint2 := livewire2OrdGet(comp2, "fingerprint")
	memo2 := livewire2OrdGet(comp2, "serverMemo")

	/* 步骤5：syncEmail */
	payload2 := &ordVal{kind: 'o',
		keys: []string{"fingerprint", "serverMemo", "updates"},
		vals: []*ordVal{fingerprint2, memo2, livewire2Updates(
			livewire2FireEvent("syncEmail", `"`+email+`"`),
		)}}
	if _, err := livewire2Post(site, site.Actions, livewire2OrdSerialize(payload2), csrf); err != nil {
		return nil, fmt.Errorf("步骤5: %w", err)
	}

	/* 步骤6：syncEmail + fetchMessages（app 组件） */
	payload2.vals[2] = livewire2Updates(
		livewire2FireEvent("syncEmail", `"`+email+`"`),
		livewire2FireEvent("fetchMessages"),
	)
	raw, err = livewire2Post(site, site.App, livewire2OrdSerialize(payload2), csrf)
	if err != nil {
		return nil, fmt.Errorf("步骤6: %w", err)
	}
	resp5, err := livewire2OrdParse(raw)
	if err != nil {
		return nil, fmt.Errorf("livewire2(%s): 步骤6响应解析失败: %w", site.Label, err)
	}
	if sm := livewire2OrdGet(resp5, "serverMemo"); sm != nil {
		if sd := livewire2OrdGet(sm, "data"); sd != nil {
			if errVal := livewire2OrdGet(sd, "error"); errVal != nil {
				errMsg, _ := livewire2OrdScalar(errVal)
				return nil, fmt.Errorf("livewire2(%s): 同步失败: %s", site.Label, errMsg)
			}
		}
	}
	livewire2MergeMemo(memo2, resp5)

	sess := livewire2Session{Site: site, CSRF: csrf, Fingerprint: fingerprint2, ServerMemo: memo2, Email: email}
	token, err := json.Marshal(sess)
	if err != nil {
		return nil, err
	}
	return &CreatedMailbox{Channel: site.Label, Email: email, Token: string(token)}, nil
}

/* livewire2GetPage GET 页面，referer 可为空 */
func livewire2GetPage(url, referer string) (string, error) {
	req, err := http.NewRequest("GET", url, nil)
	if err != nil {
		return "", err
	}
	req.Header.Set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
	req.Header.Set("User-Agent", livewire2UA)
	if referer != "" {
		req.Header.Set("Referer", referer)
	}
	resp, err := HTTPClient().Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		return "", err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return "", fmt.Errorf("livewire2: GET %s HTTP %d", url, resp.StatusCode)
	}
	return string(raw), nil
}

/* livewire2RandomLocal 生成 6-15 位随机本地名 */
func livewire2RandomLocal() string {
	const chars = "abcdefghijklmnopqrstuvwxyz0123456789"
	n := 6 + livewire2RandSrc.Intn(10)
	b := make([]byte, n)
	for i := range b {
		b[i] = chars[livewire2RandSrc.Intn(len(chars))]
	}
	return string(b)
}

/* livewire2GetEmails 通用收信（fetchMessages 轮询，content 即 HTML 正文） */
func livewire2GetEmails(token, email string) ([]NormEmail, error) {
	address := strings.TrimSpace(email)
	if address == "" {
		return nil, fmt.Errorf("livewire2: 邮箱地址为空")
	}
	if strings.TrimSpace(token) == "" {
		return nil, fmt.Errorf("livewire2: token 缺失")
	}
	var sess livewire2Session
	if err := json.Unmarshal([]byte(token), &sess); err != nil {
		return nil, fmt.Errorf("livewire2: token 解析失败: %w", err)
	}
	payload := &ordVal{kind: 'o',
		keys: []string{"fingerprint", "serverMemo", "updates"},
		vals: []*ordVal{sess.Fingerprint, sess.ServerMemo, livewire2Updates(
			livewire2FireEvent("fetchMessages"),
		)}}
	raw, err := livewire2Post(sess.Site, sess.Site.App, livewire2OrdSerialize(payload), sess.CSRF)
	if err != nil {
		return nil, err
	}
	resp, err := livewire2OrdParse(raw)
	if err != nil {
		return nil, fmt.Errorf("livewire2(%s): 收信响应解析失败: %w", sess.Site.Label, err)
	}
	sm := livewire2OrdGet(resp, "serverMemo")
	sd := livewire2OrdGet(sm, "data")
	if sd == nil {
		return nil, fmt.Errorf("livewire2(%s): 收信响应缺少 serverMemo.data", sess.Site.Label)
	}
	if errVal := livewire2OrdGet(sd, "error"); errVal != nil {
		return []NormEmail{}, nil
	}
	rows := livewire2OrdGet(sd, "messages")
	emails := []NormEmail{}
	if rows == nil || rows.kind != 'a' {
		return emails, nil
	}
	for _, row := range rows.vals {
		get := func(key string) string {
			v, ok := livewire2OrdScalar(livewire2OrdGet(row, key))
			if !ok {
				return ""
			}
			return v
		}
		content := get("content")
		emails = append(emails, NormEmail{
			ID:      get("id"),
			From:    get("sender_email"),
			To:      address,
			Subject: get("subject"),
			Text:    stripHTMLTags(content),
			HTML:    content,
			Date:    get("date"),
		})
	}
	return emails, nil
}

/* TxenGenerate txen.de 建箱 */
func TxenGenerate() (*CreatedMailbox, error) {
	return livewire2Generate(&livewire2Site{
		Label: "txen-de", Base: "https://txen.de",
		Actions: "https://txen.de/livewire/message/frontend.actions",
		App:     "https://txen.de/livewire/message/frontend.app",
		Mailbox: "https://txen.de/mailbox/",
	}, "")
}

/* TxenGetEmails txen.de 收信 */
func TxenGetEmails(token, email string) ([]NormEmail, error) {
	return livewire2GetEmails(token, email)
}

/* BurnermailboxGenerate burnermailbox.com 建箱 */
func BurnermailboxGenerate() (*CreatedMailbox, error) {
	return livewire2Generate(&livewire2Site{
		Label: "burnermailbox", Base: "https://burnermailbox.com",
		Actions: "https://burnermailbox.com/livewire/message/frontend.actions",
		App:     "https://burnermailbox.com/livewire/message/frontend.app",
		Mailbox: "https://burnermailbox.com/mailbox/",
	}, "")
}

/* BurnermailboxGetEmails burnermailbox.com 收信 */
func BurnermailboxGetEmails(token, email string) ([]NormEmail, error) {
	return livewire2GetEmails(token, email)
}

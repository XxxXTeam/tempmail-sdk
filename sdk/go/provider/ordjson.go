package provider

import (
	"bytes"
	"encoding/json"
	"fmt"
	"strconv"
	"strings"
)

/*
 * livewire2 保序 JSON 解析/序列化。
 * txen.de 与 burnermailbox.com 的 Livewire 服务端对请求中
 * fingerprint/serverMemo 的 JSON 键序敏感（键序变化会触发 500），
 * Go 标准库 json.Marshal 对 map 按字母序输出会破坏原始键序，
 * 因此这两个字段必须保持页面提取时的字节序。
 */

/* ordVal 保序 JSON 值；对象/数组递归，标量保留原始字节 */
type ordVal struct {
	kind byte // 'o' object, 'a' array, other=scalar
	keys []string
	vals []*ordVal
	raw  []byte // 标量原始字节
}

/* livewire2OrdParse 解析 JSON 文本为保序结构 */
func livewire2OrdParse(raw []byte) (*ordVal, error) {
	p := &ordParser{src: raw}
	v, err := p.parseValue()
	if err != nil {
		return nil, err
	}
	p.skipWS()
	if p.pos != len(p.src) {
		return nil, fmt.Errorf("livewire2 ordjson: 尾部多余字节 pos=%d/%d", p.pos, len(p.src))
	}
	return v, nil
}

type ordParser struct {
	src []byte
	pos int
}

func (p *ordParser) skipWS() {
	for p.pos < len(p.src) {
		switch p.src[p.pos] {
		case ' ', '\t', '\n', '\r':
			p.pos++
		default:
			return
		}
	}
}

func (p *ordParser) parseValue() (*ordVal, error) {
	p.skipWS()
	if p.pos >= len(p.src) {
		return nil, fmt.Errorf("livewire2 ordjson: 意外结束")
	}
	switch c := p.src[p.pos]; c {
	case '{':
		return p.parseObject()
	case '[':
		return p.parseArray()
	case '"':
		s, err := p.parseString()
		if err != nil {
			return nil, err
		}
		return &ordVal{kind: '"', raw: s}, nil
	default:
		start := p.pos
		for p.pos < len(p.src) {
			c := p.src[p.pos]
			if c == ',' || c == '}' || c == ']' || c == ' ' || c == '\t' || c == '\n' || c == '\r' {
				break
			}
			p.pos++
		}
		tok := p.src[start:p.pos]
		if len(tok) == 0 {
			return nil, fmt.Errorf("livewire2 ordjson: 空标量 pos=%d", start)
		}
		return &ordVal{kind: 's', raw: tok}, nil
	}
}

func (p *ordParser) parseObject() (*ordVal, error) {
	p.pos++ /* '{' */
	obj := &ordVal{kind: 'o'}
	p.skipWS()
	if p.pos < len(p.src) && p.src[p.pos] == '}' {
		p.pos++
		return obj, nil
	}
	for {
		p.skipWS()
		if p.pos >= len(p.src) || p.src[p.pos] != '"' {
			return nil, fmt.Errorf("livewire2 ordjson: 对象键应为字符串 pos=%d", p.pos)
		}
		keyRaw, err := p.parseString()
		if err != nil {
			return nil, err
		}
		key, _ := strconv.Unquote(string(keyRaw))
		p.skipWS()
		if p.pos >= len(p.src) || p.src[p.pos] != ':' {
			return nil, fmt.Errorf("livewire2 ordjson: 缺少冒号 pos=%d", p.pos)
		}
		p.pos++
		val, err := p.parseValue()
		if err != nil {
			return nil, err
		}
		obj.keys = append(obj.keys, key)
		obj.vals = append(obj.vals, val)
		p.skipWS()
		if p.pos >= len(p.src) {
			return nil, fmt.Errorf("livewire2 ordjson: 对象未闭合")
		}
		if p.src[p.pos] == ',' {
			p.pos++
			continue
		}
		if p.src[p.pos] == '}' {
			p.pos++
			return obj, nil
		}
		return nil, fmt.Errorf("livewire2 ordjson: 对象分隔符异常 pos=%d", p.pos)
	}
}

func (p *ordParser) parseArray() (*ordVal, error) {
	p.pos++ /* '[' */
	arr := &ordVal{kind: 'a'}
	p.skipWS()
	if p.pos < len(p.src) && p.src[p.pos] == ']' {
		p.pos++
		return arr, nil
	}
	for {
		val, err := p.parseValue()
		if err != nil {
			return nil, err
		}
		arr.vals = append(arr.vals, val)
		p.skipWS()
		if p.pos >= len(p.src) {
			return nil, fmt.Errorf("livewire2 ordjson: 数组未闭合")
		}
		if p.src[p.pos] == ',' {
			p.pos++
			continue
		}
		if p.src[p.pos] == ']' {
			p.pos++
			return arr, nil
		}
		return nil, fmt.Errorf("livewire2 ordjson: 数组分隔符异常 pos=%d", p.pos)
	}
}

func (p *ordParser) parseString() ([]byte, error) {
	start := p.pos
	p.pos++ /* opening quote */
	for p.pos < len(p.src) {
		switch p.src[p.pos] {
		case '\\':
			p.pos += 2
			continue
		case '"':
			p.pos++
			return p.src[start:p.pos], nil
		default:
			p.pos++
		}
	}
	return nil, fmt.Errorf("livewire2 ordjson: 字符串未闭合 pos=%d", start)
}

/* livewire2OrdSerialize 按保序结构回序列化 */
func livewire2OrdSerialize(v *ordVal) []byte {
	var buf bytes.Buffer
	livewire2OrdWrite(&buf, v)
	return buf.Bytes()
}

func livewire2OrdWrite(buf *bytes.Buffer, v *ordVal) {
	switch v.kind {
	case 'o':
		buf.WriteByte('{')
		for i, k := range v.keys {
			if i > 0 {
				buf.WriteByte(',')
			}
			kb, _ := json.Marshal(k)
			buf.Write(kb)
			buf.WriteByte(':')
			livewire2OrdWrite(buf, v.vals[i])
		}
		buf.WriteByte('}')
	case 'a':
		buf.WriteByte('[')
		for i, e := range v.vals {
			if i > 0 {
				buf.WriteByte(',')
			}
			livewire2OrdWrite(buf, e)
		}
		buf.WriteByte(']')
	default:
		buf.Write(v.raw)
	}
}

/* livewire2OrdGet 对象按键取值 */
func livewire2OrdGet(v *ordVal, key string) *ordVal {
	if v == nil || v.kind != 'o' {
		return nil
	}
	for i, k := range v.keys {
		if k == key {
			return v.vals[i]
		}
	}
	return nil
}

/* livewire2OrdSet 对象按 key 更新值；不存在时追加到末尾（保持既有键序） */
func livewire2OrdSet(v *ordVal, key string, val *ordVal) {
	if v == nil || v.kind != 'o' {
		return
	}
	for i, k := range v.keys {
		if k == key {
			v.vals[i] = val
			return
		}
	}
	v.keys = append(v.keys, key)
	v.vals = append(v.vals, val)
}

/* livewire2OrdScalar 标量转 string（用于比较/文本取值） */
func livewire2OrdScalar(v *ordVal) (string, bool) {
	if v == nil || v.kind == 'o' || v.kind == 'a' {
		return "", false
	}
	s := strings.TrimSpace(string(v.raw))
	if v.kind == '"' {
		if unq, err := strconv.Unquote(s); err == nil {
			return unq, true
		}
	}
	return s, true
}

/* MarshalJSON 保持原始键序输出 */
func (v *ordVal) MarshalJSON() ([]byte, error) {
	if v == nil {
		return []byte("null"), nil
	}
	return livewire2OrdSerialize(v), nil
}

/* UnmarshalJSON 保序解析 */
func (v *ordVal) UnmarshalJSON(data []byte) error {
	parsed, err := livewire2OrdParse(data)
	if err != nil {
		return err
	}
	*v = *parsed
	return nil
}

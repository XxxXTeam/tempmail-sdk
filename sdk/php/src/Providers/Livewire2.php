<?php

declare(strict_types=1);

namespace ChanhanzhanX\TempMail\Providers;

use ChanhanzhanX\TempMail\Email;
use ChanhanzhanX\TempMail\EmailInfo;
use ChanhanzhanX\TempMail\HttpClient;
use ChanhanzhanX\TempMail\Normalize;

/**
 * Livewire2 引擎（txen.de 与 burnermailbox.com 共用的 Laravel Livewire 组件协议）
 *
 * 建箱流程（6 步）：
 *   1. GET base → 组件1（fingerprint.name == "frontend.actions"）的 wire:initial-data
 *      提供 fingerprint/serverMemo（含 data.domains）与 hidden input 的 CSRF token。
 *   2. POST actions：syncInput user + callMethod setDomain。
 *   3. POST actions：callMethod create（effects.dispatches[0].data.type=="error" 为失败）。
 *   4. GET mailbox → 组件2（fingerprint.name == "frontend.app"）。
 *   5. POST app：fireEvent syncEmail [email]。
 *   6. POST app：fireEvent syncEmail + fetchMessages，合并响应 serverMemo 后作轮询凭据。
 * 收信：POST app fireEvent fetchMessages → serverMemo.data.messages[]，
 *       每项 {id,date,subject,sender_email,content}，content 即完整 HTML 正文。
 *
 * 协议坑：
 *   - wire:initial-data 是 HTML 属性内的 JSON，属性值引号转义为 &quot;，
 *     必须先 HTML 反转义再 JSON 解析。
 *   - 组件按 fingerprint.name 选择（与 POST URL 路径 frontend.actions/frontend.app 一致）：
 *     页面内 x-data 的 in_app 标记会命中 frontend.actions 而非收信组件 frontend.app。
 *   - 每次 POST 需带 x-csrf-token 与 x-livewire 头，且全程复用同一 Laravel 会话 Cookie；
 *     token 以 JSON 串保存 fingerprint/serverMemo/csrf/cookies/URL，收信端据此重放。
 */
final class Livewire2
{
    private const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 '
        . '(KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36';

    private const INITIAL_DATA_RE = '/wire:initial-data="([^"]*)"/';

    /**
     * 建箱：首页组件1 → setDomain → create → mailbox 组件2 → syncEmail → 保存会话 token。
     *
     * @param string $channel    渠道标识
     * @param string $base       站点首页 URL
     * @param string $actionsUrl Livewire actions 端点
     * @param string $appUrl     Livewire app 端点
     * @param string $mailboxUrl mailbox 页 URL
     */
    public static function generate(string $channel, string $base, string $actionsUrl, string $appUrl, string $mailboxUrl): EmailInfo
    {
        $cookies = [];
        $page = self::fetchPage($base, null, $cookies);
        $csrf = self::findCsrf($page);
        $comp1 = self::findComponent($page, 'frontend.actions');
        $fingerprint1 = $comp1['fingerprint'] ?? null;
        $memo1 = $comp1['serverMemo'] ?? null;
        if (!is_array($fingerprint1) || !is_array($memo1)) {
            throw new \RuntimeException('livewire2: 组件1 数据缺失');
        }
        $domains = $memo1['data']['domains'] ?? null;
        $domain = is_array($domains) && $domains !== [] ? (string) $domains[0] : '';
        if ($domain === '') {
            throw new \RuntimeException('livewire2: 无可用域名');
        }

        $local = self::randomLocal();
        $email = $local . '@' . $domain;
        $payload = [
            'fingerprint' => $fingerprint1,
            'serverMemo' => $memo1,
            'updates' => [
                self::syncInput('user', $local),
                self::callMethod('setDomain', [$domain]),
            ],
        ];
        // PHP 数组按值拷贝：merge 后必须回填 payload，否则 create 携带旧 data（user=null）
        self::mergeMemo($memo1, self::postJson($actionsUrl, $payload, $csrf, $cookies));
        $payload['serverMemo'] = $memo1;

        $payload['updates'] = [self::callMethod('create')];
        $resp2 = self::postJson($actionsUrl, $payload, $csrf, $cookies);
        $dispatches = $resp2['effects']['dispatches'] ?? null;
        if (is_array($dispatches) && isset($dispatches[0]['data']['type'])
            && $dispatches[0]['data']['type'] === 'error') {
            $message = (string) ($dispatches[0]['data']['message'] ?? '');
            throw new \RuntimeException('livewire2: 创建失败: ' . $message);
        }

        $mailbox = self::fetchPage($mailboxUrl, $base, $cookies);
        $comp2 = self::findComponent($mailbox, 'frontend.app');
        $fingerprint2 = $comp2['fingerprint'] ?? null;
        $memo2 = $comp2['serverMemo'] ?? null;
        if (!is_array($fingerprint2) || !is_array($memo2)) {
            throw new \RuntimeException('livewire2: 组件2 数据缺失');
        }

        $payload2 = [
            'fingerprint' => $fingerprint2,
            'serverMemo' => $memo2,
            'updates' => [self::fireEvent('syncEmail', [$email])],
        ];
        self::postJson($appUrl, $payload2, $csrf, $cookies);

        $payload2['updates'] = [
            self::fireEvent('syncEmail', [$email]),
            self::fireEvent('fetchMessages'),
        ];
        self::mergeMemo($memo2, self::postJson($appUrl, $payload2, $csrf, $cookies));

        $token = json_encode([
            'fingerprint' => $fingerprint2,
            'serverMemo' => $memo2,
            'csrf' => $csrf,
            'cookies' => $cookies,
            'actionsUrl' => $actionsUrl,
            'appUrl' => $appUrl,
        ]);
        if ($token === false) {
            throw new \RuntimeException('livewire2: 会话 token 序列化失败');
        }
        return new EmailInfo($channel, $email, $token);
    }

    /**
     * 收信：按 token 会话 POST app fireEvent fetchMessages（content 即完整 HTML 正文）。
     *
     * @return Email[]
     */
    public static function getEmails(string $email, ?string $token): array
    {
        $address = trim((string) $email);
        if ($address === '') {
            throw new \InvalidArgumentException('livewire2: 邮箱地址为空');
        }
        $session = json_decode(trim((string) $token), true);
        if (!is_array($session)) {
            throw new \InvalidArgumentException('livewire2: token 解析失败');
        }
        /** @var array<string,string> $cookies */
        $cookies = is_array($session['cookies'] ?? null) ? $session['cookies'] : [];
        $appUrl = trim((string) ($session['appUrl'] ?? ''));
        if ($appUrl === '') {
            throw new \InvalidArgumentException('livewire2: token 缺少 appUrl');
        }
        $resp = self::postJson(
            $appUrl,
            [
                'fingerprint' => $session['fingerprint'] ?? null,
                'serverMemo' => $session['serverMemo'] ?? null,
                'updates' => [self::fireEvent('fetchMessages')],
            ],
            (string) ($session['csrf'] ?? ''),
            $cookies,
        );
        $data = $resp['serverMemo']['data'] ?? null;
        if (!is_array($data) || array_key_exists('error', $data)) {
            return [];
        }
        $rows = $data['messages'] ?? null;
        if (!is_array($rows)) {
            return [];
        }

        $out = [];
        foreach ($rows as $row) {
            if (!is_array($row)) {
                continue;
            }
            $out[] = Normalize::email([
                'id' => (string) ($row['id'] ?? ''),
                'from' => (string) ($row['sender_email'] ?? ''),
                'to' => $address,
                'subject' => (string) ($row['subject'] ?? ''),
                'html' => (string) ($row['content'] ?? ''),
                'date' => (string) ($row['date'] ?? ''),
            ], $address);
        }
        return $out;
    }

    /**
     * 4 位随机小写字母数字 id（updates[].payload.id）。
     */
    private static function randId(): string
    {
        $chars = 'abcdefghijklmnopqrstuvwxyz0123456789';
        $id = '';
        for ($i = 0; $i < 4; $i++) {
            $id .= $chars[random_int(0, strlen($chars) - 1)];
        }
        return $id;
    }

    /**
     * 6-15 位随机本地名。
     */
    private static function randomLocal(): string
    {
        $chars = 'abcdefghijklmnopqrstuvwxyz0123456789';
        $len = random_int(6, 15);
        $local = '';
        for ($i = 0; $i < $len; $i++) {
            $local .= $chars[random_int(0, strlen($chars) - 1)];
        }
        return $local;
    }

    /**
     * 合并响应 Set-Cookie 到 cookie 映射。
     *
     * @param array<string,string> $cookies
     * @param string[]             $setCookies
     * @return array<string,string>
     */
    private static function mergeCookies(array $cookies, array $setCookies): array
    {
        foreach ($setCookies as $line) {
            $pair = trim(explode(';', $line, 2)[0]);
            if (!str_contains($pair, '=')) {
                continue;
            }
            [$name, $value] = explode('=', $pair, 2);
            $name = trim($name);
            if ($name !== '') {
                $cookies[$name] = trim($value);
            }
        }
        return $cookies;
    }

    /**
     * 将 cookie 映射序列化为 Cookie 头。
     *
     * @param array<string,string> $cookies
     */
    private static function cookieHeader(array $cookies): string
    {
        $parts = [];
        foreach ($cookies as $name => $value) {
            $parts[] = $name . '=' . $value;
        }
        return implode('; ', $parts);
    }

    /**
     * 提取首个 hidden input 的 value（CSRF token）。
     */
    private static function findCsrf(string $page): string
    {
        if (preg_match_all('/<input[^>]*>/is', $page, $tags) === false) {
            throw new \RuntimeException('livewire2: 页面缺少 CSRF token');
        }
        foreach ($tags[0] as $tag) {
            if (!str_contains($tag, 'type="hidden"') && !str_contains($tag, "type='hidden'")) {
                continue;
            }
            if (preg_match('/value="([^"]*)"/', $tag, $m) === 1) {
                return html_entity_decode($m[1], ENT_QUOTES | ENT_HTML5);
            }
        }
        throw new \RuntimeException('livewire2: 页面缺少 CSRF token');
    }

    /**
     * 按组件名提取 wire:initial-data（HTML 反转义后 JSON 解析）。
     *
     * @return array<string,mixed>
     */
    private static function findComponent(string $page, string $name): array
    {
        if (preg_match_all(self::INITIAL_DATA_RE, $page, $matches) === false) {
            throw new \RuntimeException('livewire2: 页面缺少组件 ' . $name);
        }
        foreach ($matches[1] as $raw) {
            $comp = json_decode(html_entity_decode($raw, ENT_QUOTES | ENT_HTML5), true);
            if (is_array($comp) && (($comp['fingerprint']['name'] ?? null) === $name)) {
                return $comp;
            }
        }
        throw new \RuntimeException('livewire2: 页面缺少组件 ' . $name);
    }

    /**
     * GET 页面并收集 Set-Cookie。
     *
     * @param array<string,string> $cookies
     */
    private static function fetchPage(string $url, ?string $referer, array &$cookies): string
    {
        $headers = [
            'Accept' => 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
            'Accept-Language' => 'en-US,en;q=0.9',
            'User-Agent' => self::UA,
        ];
        if ($referer !== null) {
            $headers['Referer'] = $referer;
        }
        if ($cookies !== []) {
            $headers['Cookie'] = self::cookieHeader($cookies);
        }
        $resp = HttpClient::get($url, $headers, timeout: 20);
        $status = $resp->getStatusCode();
        if ($status < 200 || $status >= 300) {
            throw new \RuntimeException('livewire2: GET ' . $url . ' http ' . $status);
        }
        $cookies = self::mergeCookies($cookies, $resp->getHeader('Set-Cookie'));
        return (string) $resp->getBody();
    }

    /**
     * POST Livewire update 端点并解析响应 JSON。
     *
     * @param array<string,mixed>  $payload
     * @param array<string,string> $cookies
     * @return array<string,mixed>
     */
    private static function postJson(string $url, array $payload, string $csrf, array &$cookies): array
    {
        $headers = [
            'Accept' => 'text/html, application/json',
            'Accept-Language' => 'en-US,en;q=0.9',
            'User-Agent' => self::UA,
            'x-csrf-token' => $csrf,
            'x-livewire' => 'true',
        ];
        if ($cookies !== []) {
            $headers['Cookie'] = self::cookieHeader($cookies);
        }
        $resp = HttpClient::post($url, $headers, json: $payload, timeout: 20);
        $cookies = self::mergeCookies($cookies, $resp->getHeader('Set-Cookie'));
        $status = $resp->getStatusCode();
        if ($status < 200 || $status >= 300) {
            throw new \RuntimeException('livewire2: http ' . $status);
        }
        return HttpClient::json($resp);
    }

    /**
     * 用响应 serverMemo 滚动合并 data/checksum/htmlHash。
     *
     * @param array<string,mixed> $memo（引用修改）
     * @param array<string,mixed> $resp
     */
    private static function mergeMemo(array &$memo, array $resp): void
    {
        $remote = $resp['serverMemo'] ?? null;
        if (!is_array($remote)) {
            return;
        }
        if (is_array($remote['data'] ?? null)) {
            $memo['data'] = is_array($memo['data'] ?? null) ? $memo['data'] : [];
            $memo['data'] = array_merge($memo['data'], $remote['data']);
        }
        if (array_key_exists('checksum', $remote)) {
            $memo['checksum'] = $remote['checksum'];
        }
        if (array_key_exists('htmlHash', $remote)) {
            $memo['htmlHash'] = $remote['htmlHash'];
        }
    }

    /**
     * 构造 syncInput update。
     *
     * @return array<string,mixed>
     */
    private static function syncInput(string $name, string $value): array
    {
        return [
            'type' => 'syncInput',
            'payload' => ['id' => self::randId(), 'name' => $name, 'value' => $value],
        ];
    }

    /**
     * 构造 callMethod update。
     *
     * @param mixed[] $params
     * @return array<string,mixed>
     */
    private static function callMethod(string $method, array $params = []): array
    {
        return [
            'type' => 'callMethod',
            'payload' => ['id' => self::randId(), 'method' => $method, 'params' => $params],
        ];
    }

    /**
     * 构造 fireEvent update。
     *
     * @param mixed[] $params
     * @return array<string,mixed>
     */
    private static function fireEvent(string $event, array $params = []): array
    {
        return [
            'type' => 'fireEvent',
            'payload' => ['id' => self::randId(), 'event' => $event, 'params' => $params],
        ];
    }
}

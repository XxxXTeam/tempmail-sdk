# frozen_string_literal: true

require "json"
require "uri"

module TempmailSdk
  module Providers
    # Livewire2 引擎 — txen-de 与 burnermailbox 共用的 Laravel Livewire 组件协议
    #
    # 建箱流程（6 步）：
    #   1. GET base → 组件1（fingerprint.name == "frontend.actions"）的 wire:initial-data
    #      提供 fingerprint/serverMemo（含 data.domains）与 hidden input 的 CSRF token。
    #   2. POST actions：syncInput user + callMethod setDomain。
    #   3. POST actions：callMethod create（effects.dispatches[0].data.type=="error" 为失败）。
    #   4. GET mailbox → 组件2（fingerprint.name == "frontend.app"）。
    #   5. POST app：fireEvent syncEmail [email]。
    #   6. POST app：fireEvent syncEmail + fetchMessages，合并响应 serverMemo 后作轮询凭据。
    # 收信：POST app fireEvent fetchMessages → serverMemo.data.messages[]，
    #       每项 {id,date,subject,sender_email,content}，content 即完整 HTML 正文。
    #
    # 协议坑：
    #   - wire:initial-data 是 HTML 属性内的 JSON，属性值引号转义为 &quot;，
    #     必须先 HTML 反转义再 JSON 解析。
    #   - 组件按 fingerprint.name 选择（与 POST URL 路径 frontend.actions/frontend.app 一致）：
    #     页面内 x-data 的 in_app 标记会命中 frontend.actions 而非收信组件 frontend.app。
    #   - 每次 POST 需带 x-csrf-token 与 x-livewire 头，且全程复用同一 Laravel 会话 Cookie；
    #     token 以 JSON 串保存 fingerprint/serverMemo/csrf/cookies/URL，收信端据此重放。
    module Livewire2
      UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " \
           "(KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"
      HEADERS = {
        "Accept" => "text/html, application/json",
        "Accept-Language" => "en-US,en;q=0.9",
        "User-Agent" => UA
      }.freeze
      INITIAL_DATA_RE = /wire:initial-data="([^"]*)"/.freeze
      INPUT_TAG_RE = /<input[^>]*>/.freeze
      HIDDEN_TYPE_RE = /type=(?:"hidden"|'hidden')/.freeze
      INPUT_VALUE_RE = /value="([^"]*)"/.freeze
      RAND_CHARS = (("a".."z").to_a + ("0".."9").to_a).freeze

      # 单站点 URL 集
      Site = Struct.new(:label, :base, :actions_url, :app_url, :mailbox_url, keyword_init: true)

      module_function

      # 生成 4 位随机小写字母数字 id（updates[].payload.id）
      # @return [String]
      def rand_id
        Array.new(4) { RAND_CHARS.sample }.join
      end

      # 生成 6-15 位随机本地名
      # @return [String]
      def random_local
        Array.new(6 + rand(10)) { RAND_CHARS.sample }.join
      end

      # 合并响应 Set-Cookie 到 cookie 映射
      # @param cookies [Hash<String, String>]
      # @param resp [Http::Response]
      # @return [Hash<String, String>]
      def merge_cookies(cookies, resp)
        resp.set_cookies.each do |line|
          pair = line.split(";", 2).first.to_s.strip
          next unless pair.include?("=")

          name, value = pair.split("=", 2)
          name = name.to_s.strip
          cookies[name] = value.to_s.strip unless name.empty?
        end
        cookies
      end

      # 将 cookie 映射序列化为 Cookie 头
      # @param cookies [Hash<String, String>]
      # @return [String]
      def cookie_header(cookies)
        cookies.map { |name, value| "#{name}=#{value}" }.join("; ")
      end

      # 提取首个 hidden input 的 value（CSRF token）
      # @param page [String]
      # @return [String]
      def find_csrf(page)
        page.scan(INPUT_TAG_RE).each do |tag|
          next unless tag.match?(HIDDEN_TYPE_RE)

          match = tag.match(INPUT_VALUE_RE)
          return HtmlUtils.unescape_entities(match[1]) if match
        end
        raise "livewire2: 页面缺少 CSRF token"
      end

      # 按组件名提取 wire:initial-data（HTML 反转义后 JSON 解析）
      # @param page [String]
      # @param name [String]
      # @return [Hash]
      def find_component(page, name)
        page.scan(INITIAL_DATA_RE).each do |(raw)|
          comp = JSON.parse(HtmlUtils.unescape_entities(raw))
          next unless comp.is_a?(Hash) && comp.dig("fingerprint", "name") == name

          return comp
        end
        raise "livewire2: 页面缺少组件 #{name}"
      end

      # GET 页面并收集 Set-Cookie
      # @param site [Site]
      # @param url [String]
      # @param referer [String, nil]
      # @param cookies [Hash<String, String>]
      # @return [String]
      def fetch_page(site, url, referer, cookies)
        headers = HEADERS.dup
        headers["Referer"] = referer if referer
        headers["Cookie"] = cookie_header(cookies) unless cookies.empty?
        resp = Http.get(url, headers: headers, timeout: 20)
        merge_cookies(cookies, resp)
        raise "livewire2(#{site.label}): GET #{url} HTTP #{resp.status_code}" unless resp.ok?

        resp.body
      end

      # POST Livewire update 端点并解析响应 JSON
      # @param site [Site]
      # @param url [String]
      # @param payload [Hash]
      # @param csrf [String]
      # @param cookies [Hash<String, String>]
      # @return [Hash]
      def post_json(site, url, payload, csrf, cookies)
        headers = HEADERS.merge("x-csrf-token" => csrf, "x-livewire" => "true")
        headers["Cookie"] = cookie_header(cookies) unless cookies.empty?
        resp = Http.post(url, headers: headers, json: payload, timeout: 20)
        merge_cookies(cookies, resp)
        raise "livewire2(#{site.label}): HTTP #{resp.status_code}" unless resp.ok?

        resp.json
      end

      # 用响应 serverMemo 滚动合并 data/checksum/htmlHash
      # @param memo [Hash]
      # @param resp [Hash]
      def merge_memo(memo, resp)
        remote = resp["serverMemo"]
        return unless remote.is_a?(Hash)

        if remote["data"].is_a?(Hash)
          memo["data"] = {} unless memo["data"].is_a?(Hash)
          memo["data"].merge!(remote["data"])
        end
        memo["checksum"] = remote["checksum"] if remote.key?("checksum")
        memo["htmlHash"] = remote["htmlHash"] if remote.key?("htmlHash")
      end

      # 构造 syncInput update
      # @param name [String]
      # @param value [String]
      # @return [Hash]
      def sync_input(name, value)
        { "type" => "syncInput", "payload" => { "id" => rand_id, "name" => name, "value" => value } }
      end

      # 构造 callMethod update
      # @param method [String]
      # @param params [Array]
      # @return [Hash]
      def call_method(method, params = [])
        { "type" => "callMethod", "payload" => { "id" => rand_id, "method" => method, "params" => params } }
      end

      # 构造 fireEvent update
      # @param event [String]
      # @param params [Array]
      # @return [Hash]
      def fire_event(event, params = [])
        { "type" => "fireEvent", "payload" => { "id" => rand_id, "event" => event, "params" => params } }
      end

      # 建箱：首页组件1 → setDomain → create → mailbox 组件2 → syncEmail → 保存会话 token
      # @param site [Site]
      # @param channel [String]
      # @return [EmailInfo]
      def generate_email(site, channel)
        cookies = {}
        page = fetch_page(site, site.base, nil, cookies)
        csrf = find_csrf(page)
        comp1 = find_component(page, "frontend.actions")
        fingerprint = comp1["fingerprint"]
        memo = comp1["serverMemo"]
        domains = memo.dig("data", "domains")
        domain = domains.is_a?(Array) ? domains.first.to_s : ""
        raise "livewire2(#{site.label}): 无可用域名" if domain.empty?

        local = random_local
        payload = {
          "fingerprint" => fingerprint,
          "serverMemo" => memo,
          "updates" => [sync_input("user", local), call_method("setDomain", [domain])]
        }
        resp = post_json(site, site.actions_url, payload, csrf, cookies)
        merge_memo(memo, resp)

        payload["updates"] = [call_method("create")]
        resp = post_json(site, site.actions_url, payload, csrf, cookies)
        dispatches = resp.dig("effects", "dispatches")
        if dispatches.is_a?(Array) && dispatches[0].is_a?(Hash)
          error = dispatches[0]["data"]
          if error.is_a?(Hash) && error["type"] == "error"
            raise "livewire2(#{site.label}): 创建失败: #{error["message"]}"
          end
        end

        email = "#{local}@#{domain}"
        mailbox = fetch_page(site, site.mailbox_url, site.base, cookies)
        comp2 = find_component(mailbox, "frontend.app")
        fingerprint2 = comp2["fingerprint"]
        memo2 = comp2["serverMemo"]

        payload2 = {
          "fingerprint" => fingerprint2,
          "serverMemo" => memo2,
          "updates" => [fire_event("syncEmail", [email])]
        }
        post_json(site, site.app_url, payload2, csrf, cookies)

        payload2["updates"] = [fire_event("syncEmail", [email]), fire_event("fetchMessages")]
        resp2 = post_json(site, site.app_url, payload2, csrf, cookies)
        data = resp2.dig("serverMemo", "data")
        if data.is_a?(Hash) && data.key?("error")
          raise "livewire2(#{site.label}): 同步失败: #{data["error"]}"
        end
        merge_memo(memo2, resp2)

        token = JSON.generate({
                                "fingerprint" => fingerprint2,
                                "serverMemo" => memo2,
                                "csrf" => csrf,
                                "cookies" => cookies,
                                "actionsUrl" => site.actions_url,
                                "appUrl" => site.app_url
                              })
        EmailInfo.new(channel: channel, email: email, token: token)
      end

      # 收信：按 token 会话 POST app fireEvent fetchMessages
      # @param site [Site]
      # @param email [String]
      # @param token [String] generate_email 返回的会话 JSON
      # @return [Array<Email>]
      def get_emails(site, email, token)
        address = (email || "").strip
        raise "livewire2(#{site.label}): 邮箱地址为空" if address.empty?
        raise "livewire2(#{site.label}): token 缺失" if token.to_s.strip.empty?

        session = begin
          JSON.parse(token)
        rescue StandardError
          raise "livewire2(#{site.label}): token 解析失败"
        end
        cookies = session["cookies"].is_a?(Hash) ? session["cookies"] : {}
        app_url = session["appUrl"].to_s.empty? ? site.app_url : session["appUrl"].to_s
        payload = {
          "fingerprint" => session["fingerprint"],
          "serverMemo" => session["serverMemo"],
          "updates" => [fire_event("fetchMessages")]
        }
        resp = post_json(site, app_url, payload, session["csrf"].to_s, cookies)
        data = resp.dig("serverMemo", "data")
        return [] unless data.is_a?(Hash)
        return [] if data.key?("error")

        rows = data["messages"]
        return [] unless rows.is_a?(Array)

        rows.filter_map do |row|
          next unless row.is_a?(Hash)

          Normalize.normalize_email({
                                      "id" => row["id"],
                                      "from" => row["sender_email"],
                                      "to" => address,
                                      "subject" => row["subject"],
                                      "html" => row["content"],
                                      "date" => row["date"]
                                    }, address)
        end
      end
    end
  end
end

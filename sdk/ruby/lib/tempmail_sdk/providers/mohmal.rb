# frozen_string_literal: true

module TempmailSdk
  module Providers
    # Mohmal 渠道 — https://www.mohmal.com
    # 会话型（connect.sid Cookie）：
    #   GET /en 建立初始会话 → POST /en/create/random 随机分配地址（不跟随 302）
    #   并从 Set-Cookie 收集会话 → GET /en/inbox 解析 data-email 与邮件行。
    # 读取时显式携带 token 中的 Cookie，不依赖共享 Cookie 罐。
    module Mohmal
      CHANNEL = "mohmal"
      BASE_URL = "https://www.mohmal.com"
      HEADERS = {
        "Accept" => "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" => "en-US,en;q=0.9",
        "User-Agent" => "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " \
                        "(KHTML, like Gecko) Chrome/149.0.0.0 Safari/537.36"
      }.freeze

      # 收件箱页的地址：<div class="email" data-email="xxx@yyy">
      ADDRESS_RE = /data-email="([^"]+@[^"]+)"/.freeze
      # 邮件行：<tr data-msg-id="N" class="unseen"> ... </tr>
      ITEM_RE = %r{<tr data-msg-id="(\d+)"[^>]*>(.*?)</tr>}mi.freeze
      # 行内三列
      SUBJECT_RE = %r{<td class="subject">(.*?)</td>}mi.freeze
      TIME_RE = %r{<td class="time">(.*?)</td>}mi.freeze
      SENDER_RE = %r{<td class="sender">(.*?)</td>}mi.freeze

      module_function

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

      # 去除 HTML 标签与常见实体，用于列表摘要字段
      # @param raw [String, nil]
      # @return [String]
      def strip_tags(raw)
        HtmlUtils.unescape_entities(raw.to_s.gsub(/<[^>]*>/, "")).strip
      end

      # 带会话拉取 /en/inbox 原始 HTML
      # @param cookie [String]
      # @return [String]
      def fetch_inbox(cookie)
        headers = HEADERS.merge("Referer" => "#{BASE_URL}/en", "Cookie" => cookie)
        resp = Http.get("#{BASE_URL}/en/inbox", headers: headers, timeout: 20)
        resp.raise_for_status
        resp.body
      end

      # 拉取单封正文（完整 HTML 邮件体）
      # @param cookie [String]
      # @param message_id [String]
      # @return [String]
      def fetch_message(cookie, message_id)
        headers = HEADERS.merge("Referer" => "#{BASE_URL}/en/inbox", "Cookie" => cookie)
        resp = Http.get("#{BASE_URL}/en/message/#{message_id}", headers: headers, timeout: 20)
        resp.ok? ? resp.body : ""
      rescue StandardError
        ""
      end

      # 创建邮箱：首页建会话 → create/random 分配地址
      # @return [EmailInfo]
      def generate_email
        home = Http.get("#{BASE_URL}/en", headers: HEADERS, timeout: 20)
        home.raise_for_status
        cookies = merge_cookies({}, home)

        # POST 不跟随重定向，从 Set-Cookie 收集 connect.sid
        create_headers = HEADERS.merge("Referer" => "#{BASE_URL}/en")
        create = Http.post("#{BASE_URL}/en/create/random", headers: create_headers, timeout: 20)
        merge_cookies(cookies, create)
        raise "mohmal: 未获取到会话 Cookie" if cookies["connect.sid"].to_s.empty?

        cookie = cookie_header(cookies)
        html = fetch_inbox(cookie)
        match = html.match(ADDRESS_RE)
        raise "mohmal: 收件箱页未返回邮箱地址" unless match

        EmailInfo.new(channel: CHANNEL, email: match[1], token: cookie)
      end

      # 读取邮件列表并逐封拉取正文
      # @param email [String]
      # @param token [String] Cookie 头（connect.sid=...）
      # @return [Array<Email>]
      def get_emails(email, token)
        cookie = (token || "").strip
        raise "mohmal: token 为空（缺少会话）" if cookie.empty?

        html = fetch_inbox(cookie)
        address = (email || "").strip
        html.scan(ITEM_RE).map do |message_id, row|
          Normalize.normalize_email({
                                      "id" => message_id,
                                      "from" => strip_tags(row[SENDER_RE, 1]),
                                      "to" => address,
                                      "subject" => strip_tags(row[SUBJECT_RE, 1]),
                                      "body" => fetch_message(cookie, message_id),
                                      "date" => strip_tags(row[TIME_RE, 1])
                                    }, address)
        end
      end
    end
  end
end

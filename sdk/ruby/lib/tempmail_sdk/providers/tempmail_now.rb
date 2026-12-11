# frozen_string_literal: true

module TempmailSdk
  module Providers
    # TempMail.now 渠道 — https://tempmail.now
    # 站点无正式 API：GET /api/temp_email 创建会话并下发 Cookie，后续 GET /fetch_emails
    # 凭 Cookie 读取整个收件箱（正文为 HTML，直接在列表返回）。
    # Cookie 值即读取凭据；Http 层无全局 Cookie 罐，读取时直接以 Cookie 头传递。
    module TempmailNow
      CHANNEL = "tempmail-now"
      BASE_URL = "https://tempmail.now"
      HEADERS = { "Accept" => "application/json" }.freeze

      module_function

      # 创建 30 分钟会话并保存 Cookie
      # @return [EmailInfo]
      def generate_email
        resp = Http.get("#{BASE_URL}/api/temp_email?duration=30", headers: HEADERS, timeout: 20)
        resp.raise_for_status
        email = resp.json["email"].to_s.strip
        cookie = cookie_header(resp)
        raise "tempmail.now: 无效的创建响应" if email.empty? || cookie.empty?

        EmailInfo.new(channel: CHANNEL, email: email, token: cookie)
      end

      # 从 Set-Cookie 头提取 name=value 对并用 "; " 拼接
      # @param resp [Http::Response]
      # @return [String]
      def cookie_header(resp)
        resp.set_cookies.filter_map do |line|
          pair = line.split(";").first.to_s.strip
          pair unless pair.empty?
        end.join("; ")
      end

      # 凭 Cookie 读取收件箱
      # @param email [String]
      # @param token [String] Cookie 头原始值
      # @return [Array<Email>]
      def get_emails(email, token)
        resp = Http.get("#{BASE_URL}/fetch_emails",
                        headers: { "Accept" => "application/json", "Cookie" => token.to_s },
                        timeout: 20)
        resp.raise_for_status
        rows = resp.json["emails"]
        return [] unless rows.is_a?(Array)

        rows.filter_map do |item|
          next unless item.is_a?(Hash)

          # body 可能是 HTML，交由 Normalize 识别并归位到 html
          Normalize.normalize_email({
                                      "id" => item["id"], "from" => item["from_address"],
                                      "subject" => item["subject"], "body" => item["body"],
                                      "received_at" => item["received_at"],
                                      "attachments" => item["attachments"]
                                    }, email)
        end
      end
    end
  end
end

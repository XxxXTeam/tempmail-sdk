# frozen_string_literal: true

require "cgi"

module TempmailSdk
  module Providers
    # imail.us.cc 渠道 — https://imail.us.cc
    # POST /v1/inbox 匿名创建并返回 access_token，读取时以 ?token= 鉴权；
    # 消息列表带 full=1 直接返回 text/html 正文。
    # 服务同时支持 rerouter.online / agpm.eu.cc / indev.eu.cc 等域名。
    module ImailUsCc
      CHANNEL = "imail-us-cc"
      BASE_URL = "https://imail.us.cc/v1"
      SUPPORTED_DOMAINS = %w[imail.us.cc rerouter.online agpm.eu.cc indev.eu.cc].freeze
      HEADERS = { "Accept" => "application/json", "Content-Type" => "application/json" }.freeze

      module_function

      # 创建邮箱，可选在服务支持的指定域名上生成
      # @param domain [String, nil] 仅白名单域名会透传，其余忽略
      # @return [EmailInfo]
      def generate_email(domain = nil)
        payload = {}
        payload["domain"] = domain if domain_supported?(domain)
        resp = Http.post("#{BASE_URL}/inbox", headers: HEADERS, json: payload, timeout: 20)
        resp.raise_for_status
        data = resp.json
        address = data["address"].to_s.strip
        token = data["access_token"].to_s.strip
        raise "imail-us-cc: 无效的创建响应" if address.empty? || token.empty?

        EmailInfo.new(channel: CHANNEL, email: address, token: token)
      end

      # 判断域名是否在服务公开域名池内
      # @param domain [String, nil]
      # @return [Boolean]
      def domain_supported?(domain)
        SUPPORTED_DOMAINS.include?(domain.to_s.strip.downcase)
      end

      # 以 full=1 读取邮件列表（含正文）
      # @param email [String]
      # @param token [String]
      # @return [Array<Email>]
      def get_emails(email, token)
        address = email.to_s.strip
        raise "imail-us-cc: 邮箱地址为空" if address.empty?

        endpoint = "#{BASE_URL}/inbox/#{CGI.escape(address).gsub('%40', '@')}/messages" \
                   "?full=1&token=#{CGI.escape(token.to_s)}"
        resp = Http.get(endpoint, headers: { "Accept" => "application/json" }, timeout: 20)
        resp.raise_for_status
        messages = resp.json["messages"]
        return [] unless messages.is_a?(Array)

        messages.filter_map do |item|
          next unless item.is_a?(Hash)

          from = item["from"].to_s
          from = item["from_name"].to_s if from.empty?
          Normalize.normalize_email({
                                      "id" => item["id"], "from" => from,
                                      "subject" => item["subject"],
                                      "text" => item["text"], "html" => item["html"],
                                      "received_at" => item["received_at"],
                                      "attachments" => item["attachments"]
                                    }, address)
        end
      end
    end
  end
end

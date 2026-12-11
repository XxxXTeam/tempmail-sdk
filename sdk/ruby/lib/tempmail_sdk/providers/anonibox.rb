# frozen_string_literal: true

require_relative "livewire2"

module TempmailSdk
  module Providers
    # anonibox 渠道 — https://anonibox.com
    # 纯 REST，免 key，Bearer token 认证（24h TTL）：
    #   POST /api/inbox 匿名建箱 → address + token
    #   GET /api/inbox/{地址}/messages 列表（地址需 URL 编码，@ → %40）
    #   GET /api/inbox/{地址}/messages/{id} 详情（净化后的 text + html）
    # 读取凭据为创建时返回的 token。
    # 坑：anonibox.com 对所有请求 307 重定向到 www.anonibox.com，
    # 跟随重定向会丢 Authorization 头导致 401，因此直接请求 www 主机。
    module Anonibox
      CHANNEL = "anonibox"
      BASE_URL = "https://www.anonibox.com/api"
      HEADERS = { "Accept" => "application/json", "Content-Type" => "application/json" }.freeze

      module_function

      # 地址进入路径前 URL 编码（@ → %40）
      # @param address [String]
      # @return [String]
      def encode_address(address)
        URI.encode_www_form_component(address)
      end

      # 统一请求并解析 JSON
      # @param method [Symbol] :get 或 :post
      # @param path [String]
      # @param token [String] Bearer token，可为空（建箱请求）
      # @return [Object]
      def request(method, path, token)
        headers = HEADERS.dup
        headers["Authorization"] = "Bearer #{token}" unless token.to_s.empty?
        resp = if method == :post
                 Http.post("#{BASE_URL}#{path}", headers: headers, json: {}, timeout: 20)
               else
                 Http.get("#{BASE_URL}#{path}", headers: headers, timeout: 20)
               end
        raise "anonibox: HTTP #{resp.status_code}" unless resp.ok?

        resp.json
      end

      # 匿名建箱（24h TTL）
      # @return [EmailInfo]
      def generate_email
        data = request(:post, "/inbox", "")
        address = (data["address"] || "").to_s.strip
        token = (data["token"] || "").to_s.strip
        raise "anonibox: 创建响应缺少 address 或 token" if address.empty? || token.empty?

        EmailInfo.new(channel: CHANNEL, email: address, token: token)
      end

      # 读取邮件列表并逐封拉取净化后的 text + html
      # @param email [String]
      # @param token [String] Bearer token
      # @return [Array<Email>]
      def get_emails(email, token)
        address = (email || "").strip
        raise "anonibox: 邮箱地址为空" if address.empty?
        raise "anonibox: token 缺失" if token.to_s.strip.empty?

        enc = encode_address(address)
        listing = request(:get, "/inbox/#{enc}/messages", token)
        items = listing["messages"]
        return [] unless items.is_a?(Array)

        items.filter_map do |item|
          next unless item.is_a?(Hash)

          message_id = item["id"].to_s
          text_body = ""
          html_body = ""
          unless message_id.empty?
            begin
              detail = request(:get, "/inbox/#{enc}/messages/#{message_id}", token)
              text_body = detail["text"].to_s
              html_body = detail["html"].to_s
            rescue StandardError
              # 单封详情失败不影响其余邮件
            end
          end
          Normalize.normalize_email({
                                      "id" => message_id,
                                      "from" => item["from"],
                                      "to" => address,
                                      "subject" => item["subject"],
                                      "text" => text_body,
                                      "html" => html_body,
                                      "date" => item["receivedAt"]
                                    }, address)
        end
      end
    end
  end
end

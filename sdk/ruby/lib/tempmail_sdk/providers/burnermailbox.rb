# frozen_string_literal: true

require_relative "livewire2"

module TempmailSdk
  module Providers
    # BurnerMailbox 渠道 — https://burnermailbox.com（Livewire2 协议，与 txen-de 共享引擎）
    # 与 txen-de 完全同协议，仅 URL 与域名不同；单域名 temeilo.com（动态返回）。
    # 站点有每日邮件数量限制，创建失败时以 effects.dispatches 报告错误。
    # 注意：mailbox 页为 /mailbox（无尾斜杠，官方 create 响应的 effects.redirect 指向它）；
    # /mailbox/ 会 301 到 /public/mailbox 再被 302 弹回首页，且 Ruby 端不跟随重定向。
    module Burnermailbox
      CHANNEL = "burnermailbox"
      SITE = Livewire2::Site.new(
        label: CHANNEL,
        base: "https://burnermailbox.com",
        actions_url: "https://burnermailbox.com/livewire/message/frontend.actions",
        app_url: "https://burnermailbox.com/livewire/message/frontend.app",
        mailbox_url: "https://burnermailbox.com/mailbox"
      ).freeze

      module_function

      # 建箱（Livewire2 六步流程）
      # @return [EmailInfo]
      def generate_email
        Livewire2.generate_email(SITE, CHANNEL)
      end

      # 收信（fetchMessages 轮询，content 即完整 HTML 正文）
      # @param email [String]
      # @param token [String] Livewire2 会话 JSON
      # @return [Array<Email>]
      def get_emails(email, token)
        Livewire2.get_emails(SITE, email, token)
      end
    end
  end
end

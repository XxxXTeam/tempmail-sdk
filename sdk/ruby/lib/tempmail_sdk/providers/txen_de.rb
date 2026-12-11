# frozen_string_literal: true

require_relative "livewire2"

module TempmailSdk
  module Providers
    # Txen 渠道 — https://txen.de（Livewire2 协议，与 burnermailbox 共享引擎）
    # 域名动态池：initial-data 的 data.domains（实测 wsym.de、xrap.de、skyrt.de、niede.de 等）
    module TxenDe
      CHANNEL = "txen-de"
      SITE = Livewire2::Site.new(
        label: CHANNEL,
        base: "https://txen.de",
        actions_url: "https://txen.de/livewire/message/frontend.actions",
        app_url: "https://txen.de/livewire/message/frontend.app",
        mailbox_url: "https://txen.de/mailbox/"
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

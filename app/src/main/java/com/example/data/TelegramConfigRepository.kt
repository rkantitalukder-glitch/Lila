package com.example.data

import android.content.Context
import com.example.model.TelegramChannelConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

class TelegramConfigRepository(
    @Suppress("UNUSED_PARAMETER") context: Context? = null
) {
    companion object {
        private const val DOC_TELEGRAM = "telegram"
        val DEFAULT_TELEGRAM_CONFIG = TelegramChannelConfig(
            id = DOC_TELEGRAM,
            channelTitle = "AutoTask Official Channel",
            channelUrl = "https://t.me/rsmarketin",
            description = "Join our Telegram channel for latest APK updates & support.",
            requireJoinBeforeRun = false
        )
    }

    fun observeTelegramConfig(@Suppress("UNUSED_PARAMETER") userId: String = ""): Flow<TelegramChannelConfig> =
        flowOf(DEFAULT_TELEGRAM_CONFIG)
}

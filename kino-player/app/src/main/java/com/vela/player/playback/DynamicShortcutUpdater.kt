package com.vela.player.playback

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.vela.player.MainActivity
import com.vela.player.R
import com.vela.player.domain.model.ContinueWatchingCard
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Maintains the dynamic launcher shortcut ("Continue: <Series> S1E4") on long-press of the app icon.
 */
@Singleton
class DynamicShortcutUpdater @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun updateContinueShortcut(card: ContinueWatchingCard?) {
        runCatching {
            if (card == null) {
                ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(SHORTCUT_ID))
                return
            }

            val epTag = if (card.isSeries && card.season != null && card.episode != null) {
                " S${card.season}E${card.episode}"
            } else ""

            val shortLabel = "Continue: ${card.title.take(16)}$epTag"
            val longLabel = "Continue: ${card.title}$epTag"

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                action = ACTION_RESUME_SHORTCUT
                putExtra(EXTRA_FINGERPRINT, card.fingerprint)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }

            val shortcut = ShortcutInfoCompat.Builder(context, SHORTCUT_ID)
                .setShortLabel(shortLabel)
                .setLongLabel(longLabel)
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_launcher_foreground))
                .setIntent(launchIntent)
                .build()

            ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
        }
    }

    companion object {
        const val SHORTCUT_ID = "vela_continue_watching"
        const val ACTION_RESUME_SHORTCUT = "com.vela.player.action.RESUME_SHORTCUT"
        const val EXTRA_FINGERPRINT = "extra_fingerprint"
    }
}

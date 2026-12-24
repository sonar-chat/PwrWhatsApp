package com.wa.beastclient.domain.settings

import android.app.KeyguardManager
import android.content.Context
import com.wa.beastclient.BuildConfig
import com.wa.beastclient.core.service.WaRealtimeService
import com.wa.beastclient.data.db.PrivacyRuleEntity
import com.wa.beastclient.data.db.WaDao
import com.wa.beastclient.domain.accounts.AccountManager
import com.wa.beastclient.domain.appearance.HomeAppearanceManager
import com.wa.beastclient.domain.security.AppLockConfig
import com.wa.beastclient.domain.security.AppLockManager
import com.wa.beastclient.domain.security.AppLockMode
import com.wa.beastclient.domain.stealth.StealthMatrixManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Exports the current Wupp settings to JSON and imports them back.
 *
 * Everything here stays on the phone: no network calls, no WhatsApp server traffic.
 *
 * Format v2 also carries per-chat settings (favorite, locked, local archive choice, privacy
 * overrides, auto-download and gallery choices) and the account they belong to. They are only
 * applied when the backup is not from a different account.
 *
 * Left out on purpose: app lock PIN / secret code, vault lock, wallpaper image paths (global and
 * per-chat), imported font files, pins, mutes, the real archive state from WhatsApp, and
 * accounts/session data. WhatsApp syncs pins, mutes and archives again after relinking.
 */
object SettingsBackupManager {

    const val DEFAULT_FILE_NAME = "PwrWhatsApp-Settings-Backup.json"

    data class ImportSummary(
        val appliedCount: Int,
        val languageChanged: Boolean,
        /** Per-chat settings written right away. */
        val chatSettingsApplied: Int = 0,
        /** Per-chat settings still waiting for their chat to show up after sync. */
        val chatSettingsPending: Int = 0,
        /** Locked flags we did not restore because unlocking would not work on this phone. */
        val lockedSkipped: Int = 0,
        /** True when the backup has per-chat settings from a different account, so they were ignored. */
        val chatsSkippedOtherAccount: Boolean = false
    ) {
        /** Everything per-chat that was restored or queued, counted in the same unit. */
        val chatSettingsTotal: Int get() = chatSettingsApplied + chatSettingsPending
    }

    /** Chat JIDs we already ran an alias lookup against, per account. Keeps the lookup rare. */
    private class AliasPassState {
        val seen = HashSet<String>()
        /** Size of the known LID/phone alias map at the last lookup, or null if none ran yet. */
        var aliasCount: Int? = null
    }

    private val aliasChecked = HashMap<String, AliasPassState>()

    /**
     * Builds the backup JSON. Reads chats from the database, so call it from a coroutine.
     * [ownJid] is the current account's JID (or "" if unknown).
     */
    suspend fun exportJson(
        dao: WaDao,
        ownJid: String,
        includeChats: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): String = withContext(Dispatchers.IO) {
        val chats = if (includeChats) collectChatEntries(dao) else emptyMap()
        SettingsBackupFormat.build(
            settings = StealthMatrixManager.exportPortableSettings(),
            homeLayout = HomeAppearanceManager.exportPortable(),
            appVersion = BuildConfig.VERSION_NAME,
            exportedAtMs = nowMs,
            account = if (includeChats) SettingsBackupFormat.accountUser(ownJid) else "",
            chats = chats
        )
    }

    /** The own JID to trust: the live one, or the one stored for the active account when logged out. */
    fun currentOwnJid(liveOwnJid: String): String =
        liveOwnJid.ifBlank { AccountManager.getActiveAccount().ownJid }

    /** Checks the JSON without changing anything. */
    internal fun preview(raw: String): SettingsBackupParseResult = SettingsBackupFormat.parse(raw)

    /** True if per-chat settings in [backup] will be applied for the account [ownJid]. */
    internal fun willApplyChats(backup: SettingsBackupParseResult.Success, ownJid: String): Boolean =
        SettingsBackupFormat.shouldApplyChats(backup.account, SettingsBackupFormat.accountUser(ownJid))

    /** Applies an already-checked backup. Call from a coroutine. */
    internal suspend fun apply(
        context: Context,
        dao: WaDao,
        backup: SettingsBackupParseResult.Success,
        ownJid: String
    ): ImportSummary = withContext(Dispatchers.IO) {
        val accountId = AccountManager.activeAccountId.value
        val languageBefore = StealthMatrixManager.config.value.appLanguage
        val appliedSettings = StealthMatrixManager.importPortableSettings(backup.settings)
        val appliedLayout = HomeAppearanceManager.importPortable(backup.homeLayout)
        val languageAfter = StealthMatrixManager.config.value.appLanguage

        var result = ChatApplyResult(0, 0, 0)
        var otherAccount = false
        if (backup.chats.isNotEmpty()) {
            if (willApplyChats(backup, ownJid)) {
                result = applyChats(context.applicationContext, accountId, dao, backup.chats, backup.account)
            } else {
                otherAccount = true
            }
        }
        ImportSummary(
            appliedCount = appliedSettings + appliedLayout,
            languageChanged = languageBefore != languageAfter,
            chatSettingsApplied = result.applied,
            chatSettingsPending = result.pendingSettings,
            lockedSkipped = result.lockedSkipped,
            chatsSkippedOtherAccount = otherAccount
        )
    }

    /**
     * Applies waiting chat settings for chats that have appeared since the restore.
     * [chatJids] is the JID set of the chat list that triggered this pass. Cheap when nothing is
     * waiting or nothing could match. Returns how many entries were applied.
     */
    suspend fun applyPendingChatSettings(
        context: Context,
        dao: WaDao,
        accountId: String,
        ownJid: String,
        chatJids: Set<String>
    ): Int = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (chatJids.isEmpty() || !SettingsBackupPending.hasAny(appContext, accountId)) return@withContext 0
        val now = System.currentTimeMillis()
        val currentUser = SettingsBackupFormat.accountUser(ownJid)

        val all = SettingsBackupPending.load(appContext, accountId)
        // Entries are removed by (jid, createdAt), so a fresh entry from a concurrent restore survives.
        val dropped = all.filter { (_, p) ->
            SettingsBackupPendingRules.isExpired(p.createdAtMs, now) ||
                SettingsBackupPendingRules.belongsToOtherAccount(p.account, currentUser)
        }.mapValues { it.value.createdAtMs }
        SettingsBackupPending.removeAll(appContext, accountId, dropped)
        val remaining = all.filterKeys { it !in dropped }
        if (remaining.isEmpty()) return@withContext 0
        // If the user switched account while we were working, leave the entries for next time.
        if (AccountManager.activeAccountId.value != accountId) return@withContext 0

        val resolved = HashMap<String, String>()
        remaining.keys.filterTo(ArrayList()) { it in chatJids }.forEach { resolved[it] = it }
        val unresolvedDm = remaining.keys.filter { it !in chatJids && SettingsBackupPendingRules.isDmJid(it) }
        if (unresolvedDm.isNotEmpty()) {
            val dmChats = chatJids.filterTo(HashSet()) { SettingsBackupPendingRules.isDmJid(it) }
            val aliasCount = WaRealtimeService.knownAliasCount(appContext)
            val shouldRun = synchronized(aliasChecked) {
                val state = aliasChecked.getOrPut(accountId) { AliasPassState() }
                if (state.seen.size > 20_000) state.seen.clear()
                SettingsBackupPendingRules.shouldRunAliasPass(dmChats, state.seen, aliasCount, state.aliasCount)
            }
            if (shouldRun) {
                WaRealtimeService.findKnownAliasesForBatch(appContext, unresolvedDm).forEach { (jid, alias) ->
                    if (alias in chatJids) resolved[jid] = alias
                }
                // Only count these chats as checked once the lookup has actually returned.
                synchronized(aliasChecked) {
                    val state = aliasChecked.getOrPut(accountId) { AliasPassState() }
                    state.seen.addAll(dmChats)
                    state.aliasCount = aliasCount
                }
            }
        }
        if (resolved.isEmpty()) return@withContext 0
        if (AccountManager.activeAccountId.value != accountId) return@withContext 0

        val lockOk = canRestoreLocked(appContext)
        val autoDownload = HashMap<String, Int>()
        val gallery = HashMap<String, Boolean>()
        val done = HashMap<String, Long>()
        try {
            for ((jid, rowJid) in resolved) {
                val p = remaining[jid] ?: continue
                applyRowSettings(dao, rowJid, rowSettingsOf(p.entry), lockOk)
                if (SettingsBackupPendingRules.needsRekey(jid, rowJid)) {
                    copyOverridesToRow(dao, rowJid, p.entry, autoDownload, gallery)
                }
                done[jid] = p.createdAtMs
            }
        } finally {
            // Write what we collected even if a later chat failed, then forget the finished entries.
            runCatching { StealthMatrixManager.importPerChatOverrides(autoDownload, gallery) }
            SettingsBackupPending.removeAll(appContext, accountId, done)
        }
        done.size
    }

    private data class ChatApplyResult(val applied: Int, val pendingSettings: Int, val lockedSkipped: Int)

    private fun rowSettingsOf(e: ChatBackupEntry) =
        RowSettings(favorite = e.favorite, locked = e.locked, archiveOverride = e.archiveOverride)

    private data class RowSettings(val favorite: Boolean?, val locked: Boolean?, val archiveOverride: Int?) {
        val isEmpty: Boolean get() = favorite == null && locked == null && archiveOverride == null
    }

    private suspend fun collectChatEntries(dao: WaDao): Map<String, ChatBackupEntry> {
        val entries = HashMap<String, ChatBackupEntry>()
        fun update(jid: String, change: (ChatBackupEntry) -> ChatBackupEntry) {
            if (!SettingsBackupFormat.isValidChatJid(jid)) return
            entries[jid] = change(entries[jid] ?: ChatBackupEntry())
        }

        dao.getAllChatsOnce().forEach { chat ->
            if (chat.isFavorite) update(chat.jid) { it.copy(favorite = true) }
            if (chat.isLocked) update(chat.jid) { it.copy(locked = true) }
            if (chat.localArchiveOverride == 1 || chat.localArchiveOverride == -1) {
                update(chat.jid) { it.copy(archiveOverride = chat.localArchiveOverride) }
            }
        }
        dao.getAllPrivacyRules().forEach { rule ->
            // "__GLOBAL__" has no "@" and is skipped by the JID check. Global privacy lives in settings.
            update(rule.jid) {
                it.copy(
                    readReceipts = rule.sendReadReceipts,
                    playedReceipts = rule.sendPlayedReceipts,
                    presence = rule.sendChatPresence
                )
            }
        }
        val cfg = StealthMatrixManager.config.value
        cfg.perChatAutoDownload.forEach { (jid, mask) ->
            if (mask in 0..StealthMatrixManager.MEDIA_ALL) update(jid) { it.copy(autoDownload = mask) }
        }
        cfg.hiddenGalleryJids.forEach { jid ->
            update(jid) { it.copy(gallery = SettingsBackupFormat.GALLERY_HIDDEN) }
        }
        cfg.visibleGalleryJids.forEach { jid ->
            if (jid !in cfg.hiddenGalleryJids) update(jid) { it.copy(gallery = SettingsBackupFormat.GALLERY_VISIBLE) }
        }
        return entries
    }

    private suspend fun applyChats(
        context: Context,
        accountId: String,
        dao: WaDao,
        chats: Map<String, ChatBackupEntry>,
        backupAccount: String
    ): ChatApplyResult {
        val lockOk = canRestoreLocked(context)
        val rowJids = resolveRowJids(context, dao, chats.keys)
        val autoDownload = HashMap<String, Int>()
        val gallery = HashMap<String, Boolean>()
        val pending = HashMap<String, SettingsBackupPending.Pending>()
        val now = System.currentTimeMillis()
        var applied = 0
        var pendingSettings = 0
        var lockedSkipped = 0

        for ((jid, entry) in chats) {
            val rowJid = rowJids[jid]
            // Privacy rules and the settings maps do not need a chat row, so write them right away.
            // If the chat is not in the database yet they go under the backup JID, and the pending
            // entry copies them to the row JID later if the chat shows up under its other alias.
            val targetJid = rowJid ?: jid
            if (entry.hasPrivacy) {
                dao.upsertPrivacyRule(
                    PrivacyRuleEntity(
                        jid = targetJid,
                        sendReadReceipts = entry.readReceipts ?: false,
                        sendPlayedReceipts = entry.playedReceipts ?: false,
                        sendChatPresence = entry.presence ?: false
                    )
                )
                applied++
            }
            entry.autoDownload?.let {
                autoDownload[targetJid] = it
                applied++
            }
            entry.gallery?.let {
                gallery[targetJid] = it == SettingsBackupFormat.GALLERY_VISIBLE
                applied++
            }

            val row = rowSettingsOf(entry)
            if (row.isEmpty && rowJid != null) continue
            if (rowJid != null) {
                if (row.locked == true && !lockOk) lockedSkipped++
                applied += applyRowSettings(dao, rowJid, row, lockOk)
            } else {
                // Chat is not in the database yet. Keep the entry and apply it after sync.
                val keptLocked = if (lockOk) entry.locked else null
                if (entry.locked == true && !lockOk) lockedSkipped++
                val kept = entry.copy(locked = keptLocked)
                pendingSettings += listOf(kept.favorite != null, kept.locked != null, kept.archiveOverride != null).count { it }
                pending[jid] = SettingsBackupPending.Pending(kept, backupAccount, now)
            }
        }

        StealthMatrixManager.importPerChatOverrides(autoDownload, gallery)
        SettingsBackupPending.putAll(context, accountId, pending)
        return ChatApplyResult(applied, pendingSettings, lockedSkipped)
    }

    /** Copies privacy / auto-download / gallery to a row that has a different JID. Never overwrites a choice made on the row. */
    private suspend fun copyOverridesToRow(
        dao: WaDao,
        rowJid: String,
        entry: ChatBackupEntry,
        autoDownload: MutableMap<String, Int>,
        gallery: MutableMap<String, Boolean>
    ) {
        val cfg = StealthMatrixManager.config.value
        if (entry.hasPrivacy && dao.getPrivacyRuleOnce(rowJid) == null) {
            dao.upsertPrivacyRule(
                PrivacyRuleEntity(
                    jid = rowJid,
                    sendReadReceipts = entry.readReceipts ?: false,
                    sendPlayedReceipts = entry.playedReceipts ?: false,
                    sendChatPresence = entry.presence ?: false
                )
            )
        }
        entry.autoDownload?.let {
            if (cfg.perChatAutoDownload[rowJid] == null) autoDownload[rowJid] = it
        }
        entry.gallery?.let {
            if (rowJid !in cfg.hiddenGalleryJids && rowJid !in cfg.visibleGalleryJids) {
                gallery[rowJid] = it == SettingsBackupFormat.GALLERY_VISIBLE
            }
        }
    }

    /** Writes favorite / locked / archive choice to an existing chat row. Returns how many values were written. */
    private suspend fun applyRowSettings(dao: WaDao, rowJid: String, row: RowSettings, lockOk: Boolean): Int {
        var written = 0
        row.favorite?.let {
            dao.updateFavorite(rowJid, it)
            written++
        }
        val locked = row.locked
        if (locked != null && (lockOk || !locked)) {
            dao.updateChatLock(rowJid, locked)
            written++
        }
        row.archiveOverride?.let {
            // Local choice only. No archive request is sent to WhatsApp.
            dao.updateArchived(rowJid, it == 1)
            written++
        }
        return written
    }

    /**
     * Finds the chat row for each backed-up JID: the JID itself first, then its known phone/LID
     * alias, using one batched alias lookup. Returns backup JID -> existing row JID.
     */
    private suspend fun resolveRowJids(context: Context, dao: WaDao, jids: Collection<String>): Map<String, String> {
        val out = HashMap<String, String>()
        val unresolvedDm = ArrayList<String>()
        for (jid in jids) {
            if (dao.getChat(jid) != null) out[jid] = jid
            else if (SettingsBackupPendingRules.isDmJid(jid)) unresolvedDm.add(jid)
        }
        if (unresolvedDm.isNotEmpty()) {
            WaRealtimeService.findKnownAliasesForBatch(context, unresolvedDm).forEach { (jid, alias) ->
                if (dao.getChat(alias) != null) out[jid] = alias
            }
        }
        return out
    }

    /**
     * Locked chats are only hidden behind the lock the user set up on this phone. We skip
     * `locked=true` when that lock could not be opened again: PIN mode without a stored PIN, or
     * device-lock mode with "hide locked chats" on while the phone has no screen lock.
     */
    private fun canRestoreLocked(context: Context): Boolean {
        AppLockManager.init(context)
        val deviceSecure = runCatching {
            (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isDeviceSecure
        }.getOrNull() ?: false
        return canRestoreLocked(AppLockManager.config.value, deviceSecure)
    }

    internal fun canRestoreLocked(cfg: AppLockConfig, deviceSecure: Boolean): Boolean = when {
        cfg.mode == AppLockMode.CUSTOM_PIN && !cfg.hasCustomPin -> false
        cfg.mode == AppLockMode.DEVICE && cfg.hideLockedChatsBehindLock && !cfg.hasSecretCode && !deviceSecure -> false
        else -> true
    }
}

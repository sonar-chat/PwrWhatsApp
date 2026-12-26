package com.wa.beastclient.core.intel

import android.content.Context
import com.wa.beastclient.core.logging.AppLogManager
import com.wa.beastclient.data.db.GroupMemberEntity
import com.wa.beastclient.data.db.WaUiDatabase
import com.wa.beastclient.data.db.displayJid
import com.wa.beastclient.data.media.EagerMediaVault
import com.wa.beastclient.domain.stealth.StealthMatrixManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes self-contained ZIP exports (groups, members, avatars, every table, vault media) to vault/exports. */
object AppExporter {
    private const val TAG = "AppExporter"

    data class ExportResult(
        val file: File,
        val groups: Int = 0,
        val members: Int = 0,
        val files: Int = 0,
        val rows: Int = 0
    )

    private fun esc(v: String): String = "\"" + v.replace("\"", "\"\"") + "\""
    private fun row(vararg cols: String): String = cols.joinToString(",") { esc(it) } + "\n"
    private fun safeName(raw: String, fallback: String = "item"): String =
        raw.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_', '.').take(48).ifBlank { fallback }

    private fun exportsDir(context: Context): File =
        File(EagerMediaVault.vaultRootDir(context), "exports").apply { mkdirs() }

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private suspend fun buildGroupRows(context: Context, onlyGroupJid: String?): Triple<String, String, Int> {
        val dao = WaUiDatabase.getInstance(context).waDao()
        val chats = dao.getAllChatsOnce()
        val groupChats = chats.filter { it.isGroup && (onlyGroupJid == null || it.jid == onlyGroupJid) }
        val contacts = dao.getAllContactsOnce().associateBy { it.jid }
        val avatars = dao.getAllVaultAvatars()
        val latestAvatarByJid: Map<String, com.wa.beastclient.data.db.VaultAvatarEntity> =
            avatars.groupBy { it.jid }.mapValues { it.value.maxByOrNull { a -> a.capturedAt } ?: it.value.first() }
        val allMembers: List<GroupMemberEntity> =
            if (onlyGroupJid != null) dao.getGroupMembersOnce(onlyGroupJid) else dao.getAllGroupMembersOnce()
        val membersByGroup = allMembers.groupBy { it.groupJid }

        val groupsCsv = StringBuilder("group_jid,group_name,member_count,about,avatar_sha256\n")
        val membersCsv = StringBuilder("group_jid,group_name,member_jid,phone_jid,display_jid,name,about,is_admin,is_super_admin,avatar_sha256,avatar_file\n")
        var memberCount = 0
        val chatName = groupChats.associate { it.jid to it.name.ifBlank { it.jid.substringBefore("@") } }

        groupChats.forEach { g ->
            val gName = chatName[g.jid] ?: g.jid
            val members = membersByGroup[g.jid].orEmpty()
            val gAvatar = g.avatarPath?.let { File(it) }?.takeIf { it.exists() }
            val gAvatarSha = runCatching { EagerMediaVault.computeSha256(gAvatar!!) }.getOrDefault("")
            groupsCsv.append(row(g.jid, gName, members.size.toString(), g.aboutText, gAvatarSha))
            members.forEach { m ->
                val disp = m.displayJid()
                val digits = disp.substringBefore("@")
                val contact = contacts[disp] ?: contacts[m.memberJid]
                val art = latestAvatarByJid[disp] ?: latestAvatarByJid[m.memberJid]
                val artFile = art?.filePath?.let { File(it) }?.takeIf { it.exists() }?.name.orEmpty()
                val name = contact?.name?.ifBlank { art?.displayName.orEmpty() } ?: art?.displayName.orEmpty()
                val about = contact?.aboutText?.ifBlank { art?.aboutText.orEmpty() } ?: art?.aboutText.orEmpty()
                membersCsv.append(
                    row(
                        g.jid, gName, m.memberJid, m.phoneJid, disp, name, about,
                        m.isAdmin.toString(), m.isSuperAdmin.toString(), art?.sha256.orEmpty(), artFile
                    )
                )
                memberCount++
            }
        }
        return Triple(groupsCsv.toString(), membersCsv.toString(), memberCount)
    }

    private fun ZipOutputStream.putText(name: String, text: String) {
        putNextEntry(ZipEntry(name))
        write(text.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun ZipOutputStream.putFile(entryName: String, file: File): Boolean {
        if (!file.exists() || !file.isFile) return false
        return runCatching {
            putNextEntry(ZipEntry(entryName))
            file.inputStream().use { it.copyTo(this) }
            closeEntry()
            true
        }.getOrDefault(false)
    }

    /** Groups ZIP: groups.csv + group_members.csv + every member/group avatar file. groupJid=null => all groups. */
    suspend fun exportGroups(context: Context, groupJid: String? = null): ExportResult? = runCatching {
        val dao = WaUiDatabase.getInstance(context).waDao()
        val (groupsCsv, membersCsv, memberCount) = buildGroupRows(context, groupJid)
        val chats = dao.getAllChatsOnce()
        val scopedGroupJids = if (groupJid != null) setOf(groupJid) else chats.filter { it.isGroup }.map { it.jid }.toSet()
        val allMembers: List<GroupMemberEntity> =
            if (groupJid != null) dao.getGroupMembersOnce(groupJid) else dao.getAllGroupMembersOnce()
        val memberJids = allMembers.filter { it.groupJid in scopedGroupJids }.flatMap { listOf(it.displayJid(), it.memberJid) }.toSet()
        val avatars = dao.getAllVaultAvatars()
        val latestByJid = avatars.groupBy { it.jid }.mapValues { it.value.maxByOrNull { a -> a.capturedAt } ?: it.value.first() }
        val memberAvatarFiles = memberJids.mapNotNull { latestByJid[it]?.filePath }.map { File(it) }.filter { it.exists() }.distinctBy { it.name }
        val groupAvatarFiles = chats.filter { it.jid in scopedGroupJids }.mapNotNull { it.avatarPath }.map { File(it) }.filter { it.exists() }

        val out = File(exportsDir(context), "groups_${stamp()}.zip")
        var files = 0
        ZipOutputStream(FileOutputStream(out)).use { zos ->
            zos.putText("groups.csv", groupsCsv)
            zos.putText("group_members.csv", membersCsv)
            memberAvatarFiles.forEach { if (zos.putFile("avatars/${it.name}", it)) files++ }
            groupAvatarFiles.forEach { if (zos.putFile("group_avatars/${it.name}", it)) files++ }
            zos.putText(
                "manifest.json",
                JSONObject()
                    .put("exportedAt", System.currentTimeMillis())
                    .put("kind", if (groupJid != null) "group" else "all_groups")
                    .put("scope", groupJid ?: "*")
                    .put("members", memberCount)
                    .put("avatarFiles", files)
                    .toString(2)
            )
        }
        ExportResult(out, groups = scopedGroupJids.size, members = memberCount, files = files)
            .also { AppLogManager.log("INFO", TAG, "group export -> ${out.absolutePath} (${out.length()} B)") }
    }.onFailure { AppLogManager.log("ERROR", TAG, "exportGroups failed: ${it.message}") }.getOrNull()

    /** Full app export: every table as CSV/NDJSON + all avatar files + all vault media (calls, status, viewonce, custom). */
    suspend fun exportEverything(context: Context): ExportResult? = runCatching {
        val dao = WaUiDatabase.getInstance(context).waDao()
        val chats = dao.getAllChatsOnce()
        val contacts = dao.getAllContactsOnce()
        val avatars = dao.getAllVaultAvatars()
        val statuses = dao.getAllStatusesOnce()
        val lookups = dao.getAllLookupCacheOnce()
        val profileHistory = dao.getAllProfileHistoryOnce()
        val presenceLogs = dao.getAllPresenceLogsOnce()
        val messages = dao.getAllMessagesOnce(20_000)
        val (groupsCsv, membersCsv, memberCount) = buildGroupRows(context, null)

        val out = File(exportsDir(context), "pwrwhatsapp_export_${stamp()}.zip")
        var files = 0
        ZipOutputStream(FileOutputStream(out)).use { zos ->
            // --- relational dumps ---
            zos.putText("groups.csv", groupsCsv)
            zos.putText("group_members.csv", membersCsv)

            val chatsCsv = StringBuilder("jid,name,is_group,about,is_favorite,is_archived,unread_count,last_message_timestamp,last_message_preview\n")
            chats.forEach { c ->
                chatsCsv.append(
                    row(
                        c.jid, c.name, c.isGroup.toString(), c.aboutText, c.isFavorite.toString(), c.isArchived.toString(),
                        c.unreadCount.toString(), c.lastMessageTimestamp.toString(), c.lastMessagePreview
                    )
                )
            }
            zos.putText("chats.csv", chatsCsv.toString())

            val contactsCsv = StringBuilder("jid,name,about,is_saved,updated_at\n")
            contacts.forEach { c ->
                contactsCsv.append(row(c.jid, c.name, c.aboutText, c.isSaved.toString(), c.updatedAt.toString()))
            }
            zos.putText("contacts.csv", contactsCsv.toString())

            val messagesSb = StringBuilder()
            messages.forEach { m ->
                messagesSb.append(
                    JSONObject()
                        .put("id", m.id).put("chat_jid", m.chatJid).put("sender_jid", m.senderJid)
                        .put("sender_name", m.senderName).put("is_from_me", m.isFromMe).put("timestamp", m.timestamp)
                        .put("msg_type", m.msgType).put("body", m.body).put("mime_type", m.mimeType)
                        .put("has_media", !m.localMediaPath.isNullOrBlank()).put("media_sha256", m.mediaSha256 ?: "")
                        .toString()
                ).append("\n")
            }
            zos.putText("messages.ndjson", messagesSb.toString())

            val avatarsCsv = EagerMediaVault.buildAvatarManifestCsv(avatars)
            zos.putText("avatars.csv", avatarsCsv)

            val lookupsSb = StringBuilder()
            lookups.forEach { l -> lookupsSb.append(JSONObject().put("phone", l.phone).put("updated_at", l.updatedAt).put("json", l.json).toString()).append("\n") }
            zos.putText("lookup_cache.ndjson", lookupsSb.toString())

            val historyCsv = StringBuilder("id,jid,contact_name,about,captured_at,avatar_path\n")
            profileHistory.forEach { h -> historyCsv.append(row(h.id.toString(), h.jid, h.contactName, h.aboutText, h.capturedAt.toString(), h.avatarPath.orEmpty())) }
            zos.putText("profile_history.csv", historyCsv.toString())

            val presenceCsv = StringBuilder("jid,contact_name,state,timestamp\n")
            presenceLogs.forEach { p -> presenceCsv.append(row(p.jid, p.contactName, p.state, p.timestamp.toString())) }
            zos.putText("presence_logs.csv", presenceCsv.toString())

            val watchCsv = StringBuilder("jid,phone,state,event_at,last_seen_at\n")
            val watchJids = StealthMatrixManager.config.value.intel.presenceWatchJids
            watchJids.forEach { jid ->
                dao.getAllPresenceWatchLogs(jid).forEach { w -> watchCsv.append(row(w.jid, w.phone, w.state, w.eventAt.toString(), w.lastSeenAt.toString())) }
            }
            zos.putText("presence_watch.csv", watchCsv.toString())

            val statusesCsv = StringBuilder("id,sender_jid,sender_name,msg_type,mime_type,caption,timestamp,is_viewed,media_file\n")
            statuses.forEach { s ->
                statusesCsv.append(row(s.id, s.senderJid, s.senderName, s.msgType, s.mimeType, s.caption, s.timestamp.toString(), s.isViewed.toString(), s.localMediaPath.orEmpty()))
            }
            zos.putText("statuses.csv", statusesCsv.toString())

            // --- media files (avatars + vault dirs) ---
            avatars.forEach { a ->
                val f = File(a.filePath)
                if (zos.putFile("avatars/${f.name}", f)) files++
            }
            listOf(
                "calls" to EagerMediaVault.callRecordingsVaultDir(context),
                "status" to EagerMediaVault.statusVaultDir(context),
                "viewonce" to EagerMediaVault.viewOnceVaultDir(context),
                "custom" to EagerMediaVault.customVaultRootDir(context)
            ).forEach { (label, dir) ->
                dir.walkTopDown().filter { it.isFile }.forEach { f ->
                    val rel = f.relativeTo(dir).path.replace('\\', '/')
                    if (zos.putFile("files/$label/$rel", f)) files++
                }
            }
            zos.putText(
                "manifest.json",
                JSONObject()
                    .put("exportedAt", System.currentTimeMillis())
                    .put("kind", "everything")
                    .put("chats", chats.size).put("contacts", contacts.size)
                    .put("groups", chats.count { it.isGroup }).put("members", memberCount)
                    .put("messages", messages.size).put("avatars", avatars.size)
                    .put("statuses", statuses.size).put("lookups", lookups.size)
                    .put("mediaFiles", files)
                    .toString(2)
            )
        }
        ExportResult(
            out,
            groups = chats.count { it.isGroup },
            members = memberCount,
            files = files,
            rows = chats.size + contacts.size + messages.size + avatars.size + lookups.size
        ).also { AppLogManager.log("INFO", TAG, "full export -> ${out.absolutePath} (${out.length()} B)") }
    }.onFailure { AppLogManager.log("ERROR", TAG, "exportEverything failed: ${it.message}") }.getOrNull()
}

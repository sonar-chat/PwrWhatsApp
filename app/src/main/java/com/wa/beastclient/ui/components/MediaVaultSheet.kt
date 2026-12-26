package com.wa.beastclient.ui.components

import com.wa.beastclient.core.i18n.appString

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import com.wa.beastclient.ui.icons.Icon
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.wa.beastclient.data.db.ChatMessage
import com.wa.beastclient.data.db.ProfileHistoryEntity
import com.wa.beastclient.data.db.SharedAvatarHashRow
import com.wa.beastclient.data.db.StatusEntity
import com.wa.beastclient.data.db.VaultAvatarEntity
import com.wa.beastclient.data.db.WaUiDatabase
import com.wa.beastclient.data.media.EagerMediaVault
import com.wa.beastclient.domain.security.AppLockConfig
import com.wa.beastclient.domain.security.AppLockManager
import com.wa.beastclient.domain.security.AppLockMode
import com.wa.beastclient.ui.theme.LocalWaColors
import com.wa.beastclient.ui.theme.contrastingContentColor
import com.wa.beastclient.ui.theme.LocalWaMonoFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.wa.beastclient.ui.theme.WuppTextSize
import com.wa.beastclient.ui.theme.WuppRadius
import androidx.compose.ui.res.stringResource
import com.wa.beastclient.R

private sealed interface VaultFolderTarget {
    data object Root : VaultFolderTarget
    data object ViewOnce : VaultFolderTarget
    data object Statuses : VaultFolderTarget
    data object CallRecordings : VaultFolderTarget
    data object Avatars : VaultFolderTarget
    data class Custom(val folderName: String) : VaultFolderTarget
}

private enum class AvatarContactPickerMode {
    SELECTED,
    EXCLUDED,
    WATCH
}

private enum class AvatarFilter { ALL, MULTI, SHARED, WATCHED }

private data class VaultFileItem(
    val title: String,
    val subtitle: String,
    val file: File,
    val mimeType: String,
    val timestampMs: Long,
    val meta: VaultAvatarEntity? = null
)

private fun guessVaultMimeType(file: File): String = when (file.extension.lowercase()) {
    "png" -> "image/png"
    "webp" -> "image/webp"
    "mp4", "mkv" -> "video/mp4"
    "wav" -> "audio/wav"
    "ogg", "opus" -> "audio/ogg"
    "m4a" -> "audio/mp4"
    else -> "image/jpeg"
}

private fun formatFileBytes(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
        else -> "$bytes B"
    }
}

private fun formatVaultDate(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    return SimpleDateFormat("MMM d · h:mm a", Locale.getDefault()).format(Date(epochMs))
}

/**
 * Locked Media Vault sheet organizing View Once captures, Saved Statuses, Call Recordings,
 * Saved Avatars, and user custom folders behind device biometrics or Wupp PIN.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaVaultSheet(
    startAtAvatars: Boolean = false,
    viewOnceMessages: List<ChatMessage>,
    statuses: List<StatusEntity>,
    vaultLockEnabled: Boolean,
    appLockConfig: AppLockConfig,
    onToggleVaultLock: (Boolean) -> Unit,
    onExportFileToGallery: (File, String, String) -> Unit,
    onDismiss: () -> Unit,
    availableContacts: List<Pair<String, String>> = emptyList(),
    avatarAutoFetchEnabled: Boolean = true,
    avatarSelectedOnly: Boolean = false,
    avatarSelectedJids: Set<String> = emptySet(),
    avatarExcludedJids: Set<String> = emptySet(),
    avatarFetchProgress: String? = null,
    onToggleAvatarAutoFetch: (Boolean) -> Unit = {},
    onSetAvatarSelectedOnly: (Boolean) -> Unit = {},
    onUpdateAvatarSelectedJids: (Set<String>) -> Unit = {},
    onUpdateAvatarExcludedJids: (Set<String>) -> Unit = {},
    onFetchAvatarsNow: () -> Unit = {},
    avatarWatchJids: Set<String> = emptySet(),
    avatarWatchAlerts: Boolean = true,
    vaultPrivateStorage: Boolean = false,
    availableGroups: List<Pair<String, String>> = emptyList(),
    onUpdateAvatarWatchJids: (Set<String>) -> Unit = {},
    onToggleAvatarWatchAlerts: (Boolean) -> Unit = {},
    onToggleVaultPrivateStorage: (Boolean) -> Unit = {},
    onFetchGroupAvatars: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val colors = LocalWaColors.current
    val mono = LocalWaMonoFamily.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var unlocked by remember(vaultLockEnabled) { mutableStateOf(!vaultLockEnabled) }
    var lockError by remember { mutableStateOf<String?>(null) }
    var pinEntry by remember { mutableStateOf("") }

    var activeFolder by remember { mutableStateOf<VaultFolderTarget>(if (startAtAvatars) VaultFolderTarget.Avatars else VaultFolderTarget.Root) }
    var folderRefreshTick by remember { mutableIntStateOf(0) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var avatarPickerMode by remember { mutableStateOf<AvatarContactPickerMode?>(null) }
    var avatarPickerSearch by remember { mutableStateOf("") }
    var previewMediaItem by remember { mutableStateOf<VaultFileItem?>(null) }
    val clipboard = LocalClipboardManager.current
    var avatarSearch by remember { mutableStateOf("") }
    var avatarFilter by remember { mutableStateOf(AvatarFilter.ALL) }
    var avatarSortByName by remember { mutableStateOf(false) }
    var avatarMeta by remember { mutableStateOf<Map<String, VaultAvatarEntity>>(emptyMap()) }
    var avatarVersionCounts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var sharedHashRows by remember { mutableStateOf<List<SharedAvatarHashRow>>(emptyList()) }
    var showSharedDialog by remember { mutableStateOf(false) }
    var timelineJid by remember { mutableStateOf<String?>(null) }
    var showGroupPicker by remember { mutableStateOf(false) }
    var avatarExportBusy by remember { mutableStateOf(false) }

    LaunchedEffect(avatarFetchProgress) {
        folderRefreshTick++
    }

    LaunchedEffect(activeFolder) {
        if (activeFolder == VaultFolderTarget.Avatars) {
            val pruned = withContext(Dispatchers.IO) {
                EagerMediaVault.pruneLowResAvatarsInVault(context)
            }
            if (pruned > 0) folderRefreshTick++
        }
    }

    // Inline audio playback state for Call Recordings folder
    var activeAudioPath by remember { mutableStateOf<String?>(null) }
    var isAudioPlaying by remember { mutableStateOf(false) }
    val mediaPlayer = remember { MediaPlayer() }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                if (mediaPlayer.isPlaying) mediaPlayer.stop()
                mediaPlayer.release()
            }
        }
    }

    val keyguardLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            unlocked = true
            lockError = null
        }
    }

    val importCustomLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        val customTarget = activeFolder as? VaultFolderTarget.Custom ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            scope.launch {
                val dir = EagerMediaVault.createCustomVaultFolder(context, customTarget.folderName)
                val imported = EagerMediaVault.importUriToVaultFolder(context, uri, dir)
                if (imported != null) {
                    folderRefreshTick++
                    Toast.makeText(context, appString(R.string.media_vault_saved_to, customTarget.folderName), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun triggerUnlockPrompt() {
        val activity = context.findFragmentActivity()
        if (appLockConfig.mode == AppLockMode.CUSTOM_PIN && appLockConfig.hasCustomPin) {
            // Inline PIN field already handles custom PIN directly.
            return
        }
        if (activity != null) {
            launchDeviceAuthPrompt(
                activity = activity,
                title = appString(R.string.media_vault_unlock_media_vault),
                subtitle = appString(R.string.media_vault_verify_identity_to_view_private_vault),
                cancelText = appString(R.string.media_vault_authentication_cancelled),
                keyguardFallbackLauncher = { intent -> keyguardLauncher.launch(intent) },
                onAuthenticated = {
                    unlocked = true
                    lockError = null
                },
                onErrorMessage = { msg -> lockError = msg }
            )
        } else {
            lockError = appString(R.string.media_vault_no_biometric_device_credential_lock_available)
        }
    }

    LaunchedEffect(vaultLockEnabled, unlocked) {
        if (vaultLockEnabled && !unlocked && appLockConfig.mode != AppLockMode.CUSTOM_PIN) {
            triggerUnlockPrompt()
        }
    }

    val customFolders = remember(folderRefreshTick) { EagerMediaVault.listCustomVaultFolders(context) }
    val callRecordFiles = remember(folderRefreshTick) {
        EagerMediaVault.callRecordingsVaultDir(context)
            .listFiles()
            ?.filter { it.isFile && it.length() > 44L }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }
    val avatarFiles = remember(folderRefreshTick) {
        EagerMediaVault.avatarVaultDir(context)
            .listFiles()
            ?.filter { it.isFile && it.length() > 0L }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }
    LaunchedEffect(activeFolder, folderRefreshTick) {
        if (activeFolder == VaultFolderTarget.Avatars) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val dao = WaUiDatabase.getInstance(context).waDao()
                    val all = dao.getAllVaultAvatars()
                    Triple(
                        all.associateBy { it.filePath },
                        all.groupBy { it.jid }.mapValues { it.value.size },
                        dao.getSharedAvatarHashes()
                    )
                }.getOrNull()
            }
            if (loaded != null) {
                avatarMeta = loaded.first
                avatarVersionCounts = loaded.second
                sharedHashRows = loaded.third
            }
        }
    }
    val statusMediaItems = remember(statuses, folderRefreshTick) {
        val fromDb = statuses.mapNotNull { st ->
            val f = st.localMediaPath?.let(::File)?.takeIf { it.exists() && it.length() > 0L } ?: return@mapNotNull null
            VaultFileItem(
                title = st.senderName.ifBlank { st.senderJid.substringBefore("@") },
                subtitle = (if (st.isRevoked) appString(R.string.media_vault_revoked) else "") + formatVaultDate(st.timestamp),
                file = f,
                mimeType = guessVaultMimeType(f),
                timestampMs = st.timestamp
            )
        }
        val knownPaths = fromDb.mapTo(HashSet()) { it.file.absolutePath }
        val extraFiles = EagerMediaVault.statusVaultDir(context)
            .listFiles()
            ?.filter { it.isFile && it.length() > 0L && !knownPaths.contains(it.absolutePath) }
            ?.map { f ->
                VaultFileItem(
                    title = f.nameWithoutExtension,
                    subtitle = formatVaultDate(f.lastModified()),
                    file = f,
                    mimeType = guessVaultMimeType(f),
                    timestampMs = f.lastModified()
                )
            }
            .orEmpty()
        (fromDb + extraFiles).sortedByDescending { it.timestampMs }
    }
    val viewOnceItems = remember(viewOnceMessages, folderRefreshTick) {
        val fromDb = viewOnceMessages.mapNotNull { msg ->
            val f = msg.localMediaPath?.let(::File)?.takeIf { it.exists() && it.length() > 0L } ?: return@mapNotNull null
            VaultFileItem(
                title = msg.senderName.ifBlank { msg.chatJid.substringBefore("@") },
                subtitle = formatVaultDate(msg.timestamp),
                file = f,
                mimeType = msg.mimeType.ifBlank { guessVaultMimeType(f) },
                timestampMs = msg.timestamp
            )
        }
        val knownPaths = fromDb.mapTo(HashSet()) { it.file.absolutePath }
        val extraFiles = EagerMediaVault.viewOnceVaultDir(context)
            .listFiles()
            ?.filter { it.isFile && it.length() > 0L && !knownPaths.contains(it.absolutePath) }
            ?.map { f ->
                VaultFileItem(
                    title = f.nameWithoutExtension,
                    subtitle = formatVaultDate(f.lastModified()),
                    file = f,
                    mimeType = guessVaultMimeType(f),
                    timestampMs = f.lastModified()
                )
            }
            .orEmpty()
        (fromDb + extraFiles).sortedByDescending { it.timestampMs }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.elevatedBar
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (activeFolder != VaultFolderTarget.Root && unlocked) {
                        IconButton(onClick = { activeFolder = VaultFolderTarget.Root }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, appString(R.string.ui_media_vault_folders), tint = colors.textPrimary)
                        }
                    } else {
                        Icon(Icons.Rounded.Shield, null, tint = colors.accentGreen, modifier = Modifier.size(22.dp))
                    }
                    Column {
                        val headerTitle = when (val target = activeFolder) {
                            VaultFolderTarget.Root -> appString(R.string.media_vault_media_vault)
                            VaultFolderTarget.ViewOnce -> appString(R.string.media_vault_view_once_saves)
                            VaultFolderTarget.Statuses -> appString(R.string.media_vault_saved_statuses)
                            VaultFolderTarget.CallRecordings -> appString(R.string.media_vault_call_recordings)
                            VaultFolderTarget.Avatars -> appString(R.string.media_vault_saved_avatars)
                            is VaultFolderTarget.Custom -> target.folderName
                        }
                        Text(headerTitle, color = colors.textPrimary, fontSize = WuppTextSize.TitleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            text = if (!unlocked) appString(R.string.media_vault_locked_private_storage) else appString(R.string.media_vault_stored_offline_on_your_device),
                            color = colors.textSecondary,
                            fontSize = WuppTextSize.Label
                        )
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, appString(R.string.common_close), tint = colors.textSecondary)
                }
            }

            if (!unlocked) {
                // Vault Lock Gate
                Card(
                    colors = CardDefaults.cardColors(containerColor = colors.appSurface),
                    shape = RoundedCornerShape(WuppRadius.XLarge),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(58.dp)
                                .clip(CircleShape)
                                .background(colors.pillActiveBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Lock, null, tint = colors.accentGreen, modifier = Modifier.size(28.dp))
                        }
                        Text(stringResource(R.string.ui_media_vault_media_vault_locked), color = colors.textPrimary, fontSize = WuppTextSize.TitleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            text = stringResource(R.string.ui_media_vault_biometric_or_pin_verification_required),
                            color = colors.textSecondary,
                            fontSize = WuppTextSize.BodySmall
                        )
                        if (appLockConfig.mode == AppLockMode.CUSTOM_PIN && appLockConfig.hasCustomPin) {
                            OutlinedTextField(
                                value = pinEntry,
                                onValueChange = { next ->
                                    val digits = next.filter { it.isDigit() }.take(8)
                                    pinEntry = digits
                                    if (digits.length >= 4 && AppLockManager.verifyCustomPin(digits)) {
                                        unlocked = true
                                        lockError = null
                                    }
                                },
                                label = { Text(stringResource(R.string.ui_media_vault_enter_wupp_pin)) },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(0.75f)
                            )
                        }
                        lockError?.let { err ->
                            Text(err, color = colors.antiDeleteRed, fontSize = WuppTextSize.Label)
                        }
                        Button(
                            onClick = {
                                if (appLockConfig.mode == AppLockMode.CUSTOM_PIN && appLockConfig.hasCustomPin) {
                                    if (AppLockManager.verifyCustomPin(pinEntry)) {
                                        unlocked = true
                                        lockError = null
                                    } else {
                                        lockError = appString(R.string.media_vault_incorrect_pin)
                                    }
                                } else {
                                    triggerUnlockPrompt()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accentGreen)
                        ) {
                            Icon(Icons.Rounded.LockOpen, null, tint = colors.accentGreen.contrastingContentColor(), modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.ui_media_vault_unlock_vault), color = colors.accentGreen.contrastingContentColor())
                        }
                    }
                }
            } else {
                // Vault Lock Toggle Bar inside Root
                if (activeFolder == VaultFolderTarget.Root) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(WuppRadius.Large))
                            .background(colors.appSurface)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.ui_media_vault_require_lock_to_open_vault), color = colors.textPrimary, fontSize = WuppTextSize.Body, fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.ui_media_vault_protects_saved_view_once_statuses), color = colors.textSecondary, fontSize = WuppTextSize.Label)
                        }
                        WuppSwitch(
                            checked = vaultLockEnabled,
                            onCheckedChange = onToggleVaultLock
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.ui_media_vault_folders), color = colors.textSecondary, fontSize = WuppTextSize.BodySmall, fontWeight = FontWeight.SemiBold)
                        TextButton(onClick = { showCreateFolderDialog = true }) {
                            Icon(Icons.Rounded.CreateNewFolder, null, tint = colors.accentGreen, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(stringResource(R.string.ui_media_vault_new_folder), color = colors.accentGreen, fontSize = WuppTextSize.BodySmall)
                        }
                    }

                    val folderCards = buildList {
                        add(Triple(appString(R.string.media_vault_statuses), appString(R.string.media_vault_items, statusMediaItems.size), Icons.Rounded.AutoStories to VaultFolderTarget.Statuses))
                        add(Triple(appString(R.string.media_vault_saved_avatars), appString(R.string.media_vault_photos, avatarFiles.size), Icons.Rounded.Face to VaultFolderTarget.Avatars))
                        add(Triple(appString(R.string.ui_full_screen_media_viewer_view_once), appString(R.string.media_vault_items, viewOnceItems.size), Icons.Rounded.VisibilityOff to VaultFolderTarget.ViewOnce))
                        add(Triple(appString(R.string.media_vault_call_recordings), appString(R.string.media_vault_calls, callRecordFiles.size), Icons.Rounded.Call to VaultFolderTarget.CallRecordings))
                        customFolders.forEach { dir ->
                            val count = dir.listFiles()?.count { it.isFile } ?: 0
                            add(Triple(dir.name, appString(R.string.media_vault_files, count), Icons.Rounded.Folder to VaultFolderTarget.Custom(dir.name)))
                        }
                    }

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(folderCards) { (title, countLabel, iconAndTarget) ->
                            val (icon, target) = iconAndTarget
                            Card(
                                colors = CardDefaults.cardColors(containerColor = colors.appSurface),
                                shape = RoundedCornerShape(WuppRadius.Large),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { activeFolder = target }
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(RoundedCornerShape(WuppRadius.Medium))
                                            .background(colors.pillActiveBg),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(icon, null, tint = colors.accentGreen, modifier = Modifier.size(20.dp))
                                    }
                                    Text(
                                        text = title,
                                        color = colors.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = WuppTextSize.BodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(countLabel, color = colors.textSecondary, fontSize = WuppTextSize.Label)
                                }
                            }
                        }
                    }
                } else if (activeFolder == VaultFolderTarget.CallRecordings) {
                    // Call Recordings List with Inline WAV Player
                    if (callRecordFiles.isEmpty()) {
                        Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.ui_media_vault_no_recorded_calls_yet_tap), color = colors.textSecondary, fontSize = WuppTextSize.Body)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(callRecordFiles, key = { it.absolutePath }) { file ->
                                val isThisPlaying = activeAudioPath == file.absolutePath && isAudioPlaying
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = colors.appSurface),
                                    shape = RoundedCornerShape(WuppRadius.Large)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        IconButton(
                                            onClick = {
                                                if (isThisPlaying) {
                                                    runCatching { mediaPlayer.pause() }
                                                    isAudioPlaying = false
                                                } else {
                                                    runCatching {
                                                        mediaPlayer.reset()
                                                        mediaPlayer.setDataSource(file.absolutePath)
                                                        mediaPlayer.setOnCompletionListener { isAudioPlaying = false }
                                                        mediaPlayer.prepare()
                                                        mediaPlayer.start()
                                                        activeAudioPath = file.absolutePath
                                                        isAudioPlaying = true
                                                    }.onFailure {
                                                        Toast.makeText(context, appString(R.string.media_vault_unable_to_play_recording), Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            },
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .background(colors.pillActiveBg)
                                        ) {
                                            Icon(
                                                imageVector = if (isThisPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                                contentDescription = appString(R.string.media_vault_play_call_recording),
                                                tint = colors.accentGreen
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = file.nameWithoutExtension.removePrefix("call_"),
                                                color = colors.textPrimary,
                                                fontSize = WuppTextSize.Body,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${formatVaultDate(file.lastModified())} · ${formatFileBytes(file.length())}",
                                                color = colors.textSecondary,
                                                fontSize = WuppTextSize.Label,
                                                fontFamily = mono
                                            )
                                        }
                                        IconButton(onClick = { onExportFileToGallery(file, file.name, "audio/wav") }) {
                                            Icon(Icons.Rounded.Download, appString(R.string.chat_doc_save_downloads), tint = colors.accentGreen)
                                        }
                                        IconButton(onClick = {
                                            if (activeAudioPath == file.absolutePath) {
                                                runCatching { mediaPlayer.stop() }
                                                isAudioPlaying = false
                                                activeAudioPath = null
                                            }
                                            file.delete()
                                            folderRefreshTick++
                                        }) {
                                            Icon(Icons.Rounded.DeleteOutline, appString(R.string.media_vault_delete_recording), tint = colors.antiDeleteRed)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (activeFolder == VaultFolderTarget.Avatars) {
                    AvatarIntelPanel(
                        modifier = Modifier.weight(1f),
                        avatarFiles = avatarFiles,
                        avatarMeta = avatarMeta,
                        sharedHashRows = sharedHashRows,
                        availableContacts = availableContacts,
                        availableGroups = availableGroups,
                        avatarWatchJids = avatarWatchJids,
                        avatarWatchAlerts = avatarWatchAlerts,
                        avatarAutoFetchEnabled = avatarAutoFetchEnabled,
                        avatarSelectedOnly = avatarSelectedOnly,
                        avatarSelectedJids = avatarSelectedJids,
                        avatarExcludedJids = avatarExcludedJids,
                        avatarFetchProgress = avatarFetchProgress,
                        vaultPrivateStorage = vaultPrivateStorage,
                        onToggleAvatarAutoFetch = onToggleAvatarAutoFetch,
                        onSetAvatarSelectedOnly = onSetAvatarSelectedOnly,
                        onOpenSelectedPicker = { avatarPickerSearch = ""; avatarPickerMode = AvatarContactPickerMode.SELECTED },
                        onOpenExcludedPicker = { avatarPickerSearch = ""; avatarPickerMode = AvatarContactPickerMode.EXCLUDED },
                        onFetchAvatarsNow = onFetchAvatarsNow,
                        onUpdateAvatarWatchJids = onUpdateAvatarWatchJids,
                        onToggleAvatarWatchAlerts = onToggleAvatarWatchAlerts,
                        onToggleVaultPrivateStorage = onToggleVaultPrivateStorage,
                        onFetchGroupAvatars = onFetchGroupAvatars,
                        onExportFileToGallery = onExportFileToGallery
                    )
                } else {
                    // Media Grid for ViewOnce, Statuses, Avatars, or Custom Folder
                    val customFolder = activeFolder as? VaultFolderTarget.Custom
                    if (activeFolder == VaultFolderTarget.Avatars) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(WuppRadius.Large))
                                .background(colors.appSurface)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Fetch pictures on app open",
                                        color = colors.textPrimary,
                                        fontSize = WuppTextSize.Body,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "Archives old & new profile photos in Vault",
                                        color = colors.textSecondary,
                                        fontSize = WuppTextSize.Label
                                    )
                                }
                                WuppSwitch(
                                    checked = avatarAutoFetchEnabled,
                                    onCheckedChange = onToggleAvatarAutoFetch
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilterChip(
                                    selected = !avatarSelectedOnly,
                                    onClick = { onSetAvatarSelectedOnly(false) },
                                    label = { Text("All contacts", fontSize = WuppTextSize.Label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = colors.pillActiveBg,
                                        selectedLabelColor = colors.accentGreen
                                    )
                                )
                                FilterChip(
                                    selected = avatarSelectedOnly,
                                    onClick = {
                                        onSetAvatarSelectedOnly(true)
                                        avatarPickerSearch = ""
                                        avatarPickerMode = AvatarContactPickerMode.SELECTED
                                    },
                                    label = {
                                        Text(
                                            text = "Selected (${avatarSelectedJids.size})",
                                            fontSize = WuppTextSize.Label
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = colors.pillActiveBg,
                                        selectedLabelColor = colors.accentGreen
                                    )
                                )
                                FilterChip(
                                    selected = avatarExcludedJids.isNotEmpty(),
                                    onClick = {
                                        avatarPickerSearch = ""
                                        avatarPickerMode = AvatarContactPickerMode.EXCLUDED
                                    },
                                    label = {
                                        Text(
                                            text = "Excluded (${avatarExcludedJids.size})",
                                            fontSize = WuppTextSize.Label
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = colors.antiDeleteRed.copy(alpha = 0.16f),
                                        selectedLabelColor = colors.antiDeleteRed
                                    )
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                OutlinedButton(
                                    onClick = onFetchAvatarsNow,
                                    enabled = avatarFetchProgress == null
                                ) {
                                    Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = avatarFetchProgress ?: "Fetch now",
                                        fontSize = WuppTextSize.Label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            // ---- Avatar intel: search / filters / timeline / export / watch / groups ----
                            OutlinedTextField(
                                value = avatarSearch,
                                onValueChange = { avatarSearch = it },
                                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = colors.textSecondary) },
                                placeholder = { Text("Search name, number, JID, about", fontSize = WuppTextSize.Label) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                listOf(
                                    AvatarFilter.ALL to "All",
                                    AvatarFilter.MULTI to "Multi-version",
                                    AvatarFilter.SHARED to "Shared photo",
                                    AvatarFilter.WATCHED to "Watched (${avatarWatchJids.size})"
                                ).forEach { (f, label) ->
                                    FilterChip(
                                        selected = avatarFilter == f,
                                        onClick = { avatarFilter = f },
                                        label = { Text(label, fontSize = WuppTextSize.Label) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = colors.pillActiveBg,
                                            selectedLabelColor = colors.accentGreen
                                        )
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(onClick = { avatarSortByName = !avatarSortByName }) {
                                    Text(if (avatarSortByName) "Sort: Name" else "Sort: Newest", fontSize = WuppTextSize.Label)
                                }
                                OutlinedButton(
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accentGreen),
                                    border = BorderStroke(1.dp, colors.accentGreen.copy(alpha = 0.55f)),
                                    onClick = {
                                        if (!avatarExportBusy) {
                                            avatarExportBusy = true
                                            scope.launch {
                                                val zip = withContext(Dispatchers.IO) {
                                                    val rows = runCatching {
                                                        WaUiDatabase.getInstance(context).waDao().getAllVaultAvatars()
                                                    }.getOrDefault(emptyList())
                                                    EagerMediaVault.exportAvatarsZip(context, rows)
                                                }
                                                avatarExportBusy = false
                                                Toast.makeText(
                                                    context,
                                                    if (zip != null) "Exported: ${zip.absolutePath}" else "Export failed",
                                                    Toast.LENGTH_LONG
                                                ).show()
                                            }
                                        }
                                    },
                                    enabled = !avatarExportBusy
                                ) {
                                    Text(if (avatarExportBusy) "Exporting…" else "Export ZIP+CSV", fontSize = WuppTextSize.Label)
                                }
                                OutlinedButton(
                                    onClick = { showSharedDialog = true },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accentGreen),
                                    border = BorderStroke(1.dp, colors.accentGreen.copy(alpha = 0.55f))
                                ) {
                                    Text("Shared (${sharedHashRows.size})", fontSize = WuppTextSize.Label)
                                }
                                OutlinedButton(
                                    onClick = { showGroupPicker = true },
                                    enabled = availableGroups.isNotEmpty(),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accentGreen, disabledContentColor = colors.textSecondary),
                                    border = BorderStroke(1.dp, colors.accentGreen.copy(alpha = 0.55f))
                                ) {
                                    Text("Fetch group members…", fontSize = WuppTextSize.Label)
                                }
                                OutlinedButton(
                                    onClick = { avatarPickerSearch = ""; avatarPickerMode = AvatarContactPickerMode.WATCH },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accentGreen),
                                    border = BorderStroke(1.dp, colors.accentGreen.copy(alpha = 0.55f))
                                ) {
                                    Text("Watchlist (${avatarWatchJids.size})", fontSize = WuppTextSize.Label)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Alert when watched contact changes picture", color = colors.textPrimary, fontSize = WuppTextSize.Body, fontWeight = FontWeight.SemiBold)
                                    Text("Also re-fetches watched contacts every 6h", color = colors.textSecondary, fontSize = WuppTextSize.Label)
                                }
                                WuppSwitch(checked = avatarWatchAlerts, onCheckedChange = onToggleAvatarWatchAlerts)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Keep vault private (app storage)", color = colors.textPrimary, fontSize = WuppTextSize.Body, fontWeight = FontWeight.SemiBold)
                                    Text("Off = Android/media/<pkg>/vault, visible to file browsers", color = colors.textSecondary, fontSize = WuppTextSize.Label)
                                }
                                WuppSwitch(checked = vaultPrivateStorage, onCheckedChange = onToggleVaultPrivateStorage)
                            }
                        }
                    }
                    if (customFolder != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    importCustomLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Add, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(stringResource(R.string.ui_media_vault_import_media), fontSize = WuppTextSize.BodySmall)
                            }
                            OutlinedButton(
                                onClick = {
                                    EagerMediaVault.deleteCustomVaultFolder(context, customFolder.folderName)
                                    activeFolder = VaultFolderTarget.Root
                                    folderRefreshTick++
                                }
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, null, tint = colors.antiDeleteRed, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.ui_media_vault_delete_folder), color = colors.antiDeleteRed, fontSize = WuppTextSize.BodySmall)
                            }
                        }
                    }

                    val gridItems: List<VaultFileItem> = when (activeFolder) {
                        VaultFolderTarget.ViewOnce -> viewOnceItems
                        VaultFolderTarget.Statuses -> statusMediaItems
                        VaultFolderTarget.Avatars -> {
                            val q = avatarSearch.trim().lowercase()
                            avatarFiles
                                .map { f -> f to avatarMeta[f.absolutePath] }
                                .filter { (f, m) ->
                                    val matchQ = q.isEmpty() ||
                                        f.name.lowercase().contains(q) ||
                                        (m?.pn?.contains(q) == true) ||
                                        (m?.jid?.lowercase()?.contains(q) == true) ||
                                        (m?.pushname?.lowercase()?.contains(q) == true) ||
                                        (m?.aboutText?.lowercase()?.contains(q) == true)
                                    val matchFilter = when (avatarFilter) {
                                        AvatarFilter.ALL -> true
                                        AvatarFilter.MULTI -> (m?.jid?.let { avatarVersionCounts[it] ?: 0 } ?: 0) > 1
                                        AvatarFilter.SHARED -> m?.sha256?.let { h -> sharedHashRows.any { it.sha256 == h } } == true
                                        AvatarFilter.WATCHED -> m?.jid?.let { j ->
                                            avatarWatchJids.any { w -> w.substringBefore("@") == j.substringBefore("@") }
                                        } == true
                                    }
                                    matchQ && matchFilter
                                }
                                .let { list ->
                                    if (avatarSortByName) list.sortedBy { it.second?.displayName?.lowercase() ?: it.first.name.lowercase() }
                                    else list
                                }
                                .map { (f, m) ->
                                    val pnLabel = m?.pn?.takeIf { it.isNotBlank() }?.let { "+$it" }
                                    val count = m?.jid?.let { avatarVersionCounts[it] ?: 0 } ?: 0
                                    VaultFileItem(
                                        title = m?.displayName?.takeIf { it.isNotBlank() } ?: EagerMediaVault.parseAvatarVaultDisplayTitle(f),
                                        subtitle = listOfNotNull(pnLabel, formatVaultDate(f.lastModified()), if (count > 1) "×$count" else null).joinToString(" · "),
                                        file = f,
                                        mimeType = guessVaultMimeType(f),
                                        timestampMs = f.lastModified(),
                                        meta = m
                                    )
                                }
                        }
                        is VaultFolderTarget.Custom -> EagerMediaVault.createCustomVaultFolder(context, customFolder!!.folderName)
                            .listFiles()
                            ?.filter { it.isFile && it.length() > 0L }
                            ?.sortedByDescending { it.lastModified() }
                            ?.map { f ->
                                VaultFileItem(
                                    title = f.nameWithoutExtension,
                                    subtitle = formatVaultDate(f.lastModified()),
                                    file = f,
                                    mimeType = guessVaultMimeType(f),
                                    timestampMs = f.lastModified()
                                )
                            }
                            .orEmpty()
                        else -> emptyList()
                    }

                    if (gridItems.isEmpty()) {
                        Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.ui_media_vault_this_folder_is_empty), color = colors.textSecondary, fontSize = WuppTextSize.Body)
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(bottom = 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(gridItems, key = { it.file.absolutePath }) { item ->
                                val thumb by produceState<ImageBitmap?>(initialValue = null, item.file.absolutePath) {
                                    value = withContext(Dispatchers.IO) {
                                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                                        BitmapFactory.decodeFile(item.file.absolutePath, opts)?.asImageBitmap()
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(WuppRadius.Medium))
                                        .background(colors.appSurface)
                                        .border(0.7.dp, colors.divider, RoundedCornerShape(WuppRadius.Medium))
                                        .clickable { previewMediaItem = item },
                                    contentAlignment = Alignment.BottomStart
                                ) {
                                    if (thumb != null) {
                                        Image(
                                            bitmap = thumb!!,
                                            contentDescription = item.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(Color(0x99000000))
                                            .padding(horizontal = 6.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = item.title,
                                            color = Color.White,
                                            fontSize = WuppTextSize.Caption,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    avatarPickerMode?.let { mode ->
        val isExcludeMode = mode == AvatarContactPickerMode.EXCLUDED
        val activeSet = when (mode) {
            AvatarContactPickerMode.EXCLUDED -> avatarExcludedJids
            AvatarContactPickerMode.WATCH -> avatarWatchJids
            else -> avatarSelectedJids
        }
        val onUpdateSet: (Set<String>) -> Unit = when (mode) {
            AvatarContactPickerMode.EXCLUDED -> onUpdateAvatarExcludedJids
            AvatarContactPickerMode.WATCH -> onUpdateAvatarWatchJids
            else -> onUpdateAvatarSelectedJids
        }
        val query = avatarPickerSearch.trim().lowercase()
        val filteredContacts = remember(availableContacts, query) {
            if (query.isBlank()) availableContacts
            else availableContacts.filter { (jid, name) ->
                name.lowercase().contains(query) || jid.substringBefore("@").contains(query)
            }
        }
        AlertDialog(
            onDismissRequest = { avatarPickerMode = null },
            containerColor = colors.elevatedBar,
            title = {
                Text(
                    text = when (mode) {
                        AvatarContactPickerMode.EXCLUDED -> "Exclude contacts (${activeSet.size})"
                        AvatarContactPickerMode.WATCH -> "Watchlist (${activeSet.size})"
                        else -> "Select contacts (${activeSet.size})"
                    },
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = avatarPickerSearch,
                        onValueChange = { avatarPickerSearch = it },
                        leadingIcon = { Icon(Icons.Rounded.Search, null, tint = colors.textSecondary) },
                        placeholder = { Text("Search contacts") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(280.dp)
                    ) {
                        items(filteredContacts, key = { it.first }) { (jid, name) ->
                            val checked = jid in activeSet
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val next = activeSet.toMutableSet()
                                        if (checked) next.remove(jid) else next.add(jid)
                                        onUpdateSet(next)
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        val next = activeSet.toMutableSet()
                                        if (isChecked) next.add(jid) else next.remove(jid)
                                        onUpdateSet(next)
                                    }
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = name,
                                        color = colors.textPrimary,
                                        fontSize = WuppTextSize.Body,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = jid.substringBefore("@"),
                                        color = colors.textSecondary,
                                        fontSize = WuppTextSize.Label,
                                        fontFamily = mono
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { avatarPickerMode = null },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentGreen)
                ) {
                    Text(
                        text = "Done",
                        color = colors.accentGreen.contrastingContentColor()
                    )
                }
            },
            dismissButton = {
                if (activeSet.isNotEmpty()) {
                    TextButton(onClick = { onUpdateSet(emptySet()) }) {
                        Text("Clear", color = colors.textSecondary)
                    }
                }
            }
        )
    }

    if (showCreateFolderDialog) {
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            containerColor = colors.elevatedBar,
            title = { Text(stringResource(R.string.ui_media_vault_create_vault_folder), color = colors.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it.take(36) },
                    label = { Text(stringResource(R.string.ui_media_vault_folder_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newFolderName.isNotBlank()) {
                            EagerMediaVault.createCustomVaultFolder(context, newFolderName)
                            newFolderName = ""
                            folderRefreshTick++
                            showCreateFolderDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentGreen)
                ) {
                    Text(stringResource(R.string.ui_media_vault_create), color = colors.accentGreen.contrastingContentColor())
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFolderDialog = false }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    previewMediaItem?.let { item ->
        val fullBmp by produceState<ImageBitmap?>(initialValue = null, item.file.absolutePath) {
            value = withContext(Dispatchers.IO) {
                decodeBoundedBitmap(item.file.absolutePath)?.asImageBitmap()
            }
        }
        AlertDialog(
            onDismissRequest = { previewMediaItem = null },
            containerColor = colors.elevatedBar,
            title = { Text(item.title, color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = WuppTextSize.Title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    fullBmp?.let { bmp ->
                        Image(
                            bitmap = bmp,
                            contentDescription = item.title,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(290.dp)
                                .clip(RoundedCornerShape(WuppRadius.Medium))
                        )
                    }
                    Text("${item.subtitle} · ${formatFileBytes(item.file.length())}", color = colors.textSecondary, fontSize = WuppTextSize.Label)
                    item.meta?.let { m ->
                        val detailLines = listOfNotNull(
                            "JID: ${m.jid}".takeIf { m.jid.isNotBlank() },
                            "PN: ${m.pn}".takeIf { m.pn.isNotBlank() },
                            "LID: ${m.lid}".takeIf { m.lid.isNotBlank() },
                            "Pushname: ${m.pushname}".takeIf { m.pushname.isNotBlank() },
                            "About: ${m.aboutText}".takeIf { m.aboutText.isNotBlank() },
                            "Groups: ${m.groups}".takeIf { m.groups.isNotBlank() },
                            "Source: ${m.source} · ${m.width}×${m.height} · ${formatFileBytes(m.sizeBytes)}",
                            "Captured: ${formatVaultDate(m.capturedAt)}",
                            "SHA-256: ${m.sha256}",
                            "EXIF: ${m.exif}".takeIf { m.exif.isNotBlank() }
                        )
                        detailLines.forEach { line ->
                            Text(line, color = colors.textSecondary, fontSize = WuppTextSize.Label, fontFamily = mono)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { clipboard.setText(AnnotatedString(m.jid)) }) { Text("Copy JID", fontSize = WuppTextSize.Label) }
                            if (m.pn.isNotBlank()) {
                                TextButton(onClick = { clipboard.setText(AnnotatedString(m.pn)) }) { Text("Copy PN", fontSize = WuppTextSize.Label) }
                            }
                            TextButton(onClick = { timelineJid = m.jid; previewMediaItem = null }) { Text("Timeline", fontSize = WuppTextSize.Label) }
                            TextButton(onClick = {
                                runCatching {
                                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", item.file)
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = item.mimeType
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(send, "Share avatar"))
                                }
                            }) { Text("Share", fontSize = WuppTextSize.Label) }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onExportFileToGallery(item.file, item.file.name, item.mimeType)
                        previewMediaItem = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentGreen)
                ) {
                    Text(stringResource(R.string.ui_media_vault_save_to_gallery), color = colors.accentGreen.contrastingContentColor())
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            item.file.delete()
                            previewMediaItem = null
                            folderRefreshTick++
                        }
                    ) {
                        Text(stringResource(R.string.chat_peek_delete), color = colors.antiDeleteRed)
                    }
                    TextButton(onClick = { previewMediaItem = null }) { Text(stringResource(R.string.common_close)) }
                }
            }
        )
    }

    timelineJid?.let { jid -> AvatarTimelineDialog(jid = jid, onDismiss = { timelineJid = null }) }
    if (showSharedDialog) {
        SharedAvatarsDialog(rows = sharedHashRows, onDismiss = { showSharedDialog = false })
    }
    if (showGroupPicker) {
        GroupPickerDialog(
            groups = availableGroups,
            onPick = { g -> showGroupPicker = false; onFetchGroupAvatars(g) },
            onDismiss = { showGroupPicker = false }
        )
    }
}

private data class AvatarContactSummary(
    val jid: String,
    val name: String,
    val pn: String,
    val pushname: String,
    val about: String,
    val versionCount: Int,
    val lastChangeAt: Long,
    val latestPath: String
)

@Composable
private fun AvatarIntelPanel(
    modifier: Modifier = Modifier,
    avatarFiles: List<File>,
    avatarMeta: Map<String, VaultAvatarEntity>,
    sharedHashRows: List<SharedAvatarHashRow>,
    availableContacts: List<Pair<String, String>>,
    availableGroups: List<Pair<String, String>>,
    avatarWatchJids: Set<String>,
    avatarWatchAlerts: Boolean,
    avatarAutoFetchEnabled: Boolean,
    avatarSelectedOnly: Boolean,
    avatarSelectedJids: Set<String>,
    avatarExcludedJids: Set<String>,
    avatarFetchProgress: String?,
    vaultPrivateStorage: Boolean,
    onToggleAvatarAutoFetch: (Boolean) -> Unit,
    onSetAvatarSelectedOnly: (Boolean) -> Unit,
    onOpenSelectedPicker: () -> Unit,
    onOpenExcludedPicker: () -> Unit,
    onFetchAvatarsNow: () -> Unit,
    onUpdateAvatarWatchJids: (Set<String>) -> Unit,
    onToggleAvatarWatchAlerts: (Boolean) -> Unit,
    onToggleVaultPrivateStorage: (Boolean) -> Unit,
    onFetchGroupAvatars: (String) -> Unit,
    onExportFileToGallery: (File, String, String) -> Unit
) {
    val context = LocalContext.current
    val colors = LocalWaColors.current
    val mono = LocalWaMonoFamily.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var search by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var showGroupPicker by remember { mutableStateOf(false) }
    var detailJid by remember { mutableStateOf<String?>(null) }
    var exportBusy by remember { mutableStateOf(false) }

    val contacts = remember(avatarMeta) {
        avatarMeta.values.groupBy { it.jid }.map { (jid, rows) ->
            val sorted = rows.sortedBy { it.capturedAt }
            val latest = sorted.last()
            AvatarContactSummary(
                jid = jid,
                name = latest.displayName.ifBlank { jid.substringBefore("@") },
                pn = latest.pn,
                pushname = latest.pushname,
                about = latest.aboutText,
                versionCount = sorted.size,
                lastChangeAt = latest.capturedAt,
                latestPath = latest.filePath
            )
        }.sortedByDescending { it.lastChangeAt }
    }
    val unindexed = avatarFiles.count { avatarMeta[it.absolutePath] == null }
    val q = search.trim().lowercase()
    val filteredContacts = remember(contacts, q) {
        if (q.isBlank()) contacts else contacts.filter { c ->
            c.name.lowercase().contains(q) || c.pn.contains(q) || c.jid.lowercase().contains(q) ||
                c.pushname.lowercase().contains(q) || c.about.lowercase().contains(q)
        }
    }
    fun isWatched(jid: String): Boolean = avatarWatchJids.any { it.substringBefore("@") == jid.substringBefore("@") }
    fun toggleWatch(jid: String) {
        val next = avatarWatchJids.toMutableSet()
        val existing = next.firstOrNull { it.substringBefore("@") == jid.substringBefore("@") }
        if (existing != null) next.remove(existing) else next.add(jid)
        onUpdateAvatarWatchJids(next)
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${contacts.size} contacts · ${avatarFiles.size} photos", color = colors.textSecondary, fontSize = WuppTextSize.Label)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = { showSettings = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.accentGreen)
                ) { Text("Settings", fontSize = WuppTextSize.Label) }
                TextButton(
                    enabled = !exportBusy,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = colors.accentGreen,
                        disabledContentColor = colors.textSecondary
                    ),
                    onClick = {
                        if (!exportBusy) {
                            exportBusy = true
                            scope.launch {
                                val zip = withContext(Dispatchers.IO) {
                                    val rows = runCatching {
                                        WaUiDatabase.getInstance(context).waDao().getAllVaultAvatars()
                                    }.getOrDefault(emptyList())
                                    EagerMediaVault.exportAvatarsZip(context, rows)
                                }
                                exportBusy = false
                                Toast.makeText(
                                    context,
                                    if (zip != null) "Exported: ${zip.absolutePath}" else "Export failed",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                ) { Text(if (exportBusy) "Exporting…" else "Export", fontSize = WuppTextSize.Label) }
            }
        }
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            leadingIcon = { Icon(Icons.Rounded.Search, null, tint = colors.textSecondary) },
            placeholder = { Text("Search name, number, JID, about", fontSize = WuppTextSize.Label) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                0 to "Contacts (${contacts.size})",
                1 to "Shared (${sharedHashRows.size})",
                2 to "Watchlist (${avatarWatchJids.size})"
            ).forEach { (idx, label) ->
                FilterChip(
                    selected = tab == idx,
                    onClick = { tab = idx },
                    label = { Text(label, fontSize = WuppTextSize.Label) },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = colors.appSurface,
                        labelColor = colors.textPrimary,
                        selectedContainerColor = colors.pillActiveBg,
                        selectedLabelColor = colors.accentGreen
                    )
                )
            }
        }
        if (unindexed > 0) {
            Text("$unindexed photos not indexed yet — tap Fetch all to index them", color = colors.textSecondary, fontSize = WuppTextSize.Label)
        }
        if (tab == 0) {
            if (filteredContacts.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(
                        if (contacts.isEmpty()) "No avatars indexed yet — tap Fetch all" else "No matches",
                        color = colors.textSecondary,
                        fontSize = WuppTextSize.Body
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(filteredContacts, key = { it.jid }) { c ->
                        AvatarContactRow(
                            c = c,
                            watched = isWatched(c.jid),
                            onToggleWatch = { toggleWatch(c.jid) },
                            onClick = { detailJid = c.jid }
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onFetchAvatarsNow,
                    enabled = avatarFetchProgress == null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentGreen,
                        contentColor = colors.accentGreen.contrastingContentColor(),
                        disabledContainerColor = colors.accentGreen.copy(alpha = 0.35f),
                        disabledContentColor = colors.textSecondary
                    )
                ) {
                    Text(
                        avatarFetchProgress ?: "Fetch all",
                        fontSize = WuppTextSize.Label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = { showGroupPicker = true },
                    enabled = availableGroups.isNotEmpty(),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = colors.accentGreen,
                        disabledContentColor = colors.textSecondary
                    ),
                    border = BorderStroke(1.dp, colors.accentGreen.copy(alpha = 0.55f))
                ) {
                    Text("Fetch group members…", fontSize = WuppTextSize.Label)
                }
            }
        } else if (tab == 1) {
            if (sharedHashRows.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("No identical photos across different accounts", color = colors.textSecondary, fontSize = WuppTextSize.Body)
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(sharedHashRows, key = { it.sha256 }) { r ->
                        val sample = avatarMeta.values.firstOrNull { it.sha256 == r.sha256 }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = colors.appSurface),
                            shape = RoundedCornerShape(WuppRadius.Large)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (sample != null) {
                                    val bmp by produceState<ImageBitmap?>(initialValue = null, sample.filePath) {
                                        value = withContext(Dispatchers.IO) {
                                            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                                            BitmapFactory.decodeFile(sample.filePath, opts)?.asImageBitmap()
                                        }
                                    }
                                    if (bmp != null) {
                                        Image(
                                            bitmap = bmp!!,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(WuppRadius.Medium))
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${r.jidCount} accounts share this photo",
                                        color = colors.accentGreen,
                                        fontSize = WuppTextSize.Body,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    r.jids.split(",").forEach { j ->
                                        Text(j.trim(), color = colors.textSecondary, fontSize = WuppTextSize.Caption, fontFamily = mono)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Alert when watched contact changes picture", color = colors.textPrimary, fontSize = WuppTextSize.Body, modifier = Modifier.weight(1f))
                WuppSwitch(checked = avatarWatchAlerts, onCheckedChange = onToggleAvatarWatchAlerts)
            }
            val watched = filteredContacts.filter { isWatched(it.jid) }
            if (watched.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("Star a contact in the Contacts tab to watch it", color = colors.textSecondary, fontSize = WuppTextSize.Body)
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(watched, key = { it.jid }) { c ->
                        AvatarContactRow(
                            c = c,
                            watched = true,
                            onToggleWatch = { toggleWatch(c.jid) },
                            onClick = { detailJid = c.jid }
                        )
                    }
                }
            }
        }
    }

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            containerColor = colors.elevatedBar,
            title = { Text("Avatar Intel settings", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Fetch pictures on app open", color = colors.textPrimary, fontSize = WuppTextSize.Body, modifier = Modifier.weight(1f))
                        WuppSwitch(checked = avatarAutoFetchEnabled, onCheckedChange = onToggleAvatarAutoFetch)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Alert on watched changes", color = colors.textPrimary, fontSize = WuppTextSize.Body, modifier = Modifier.weight(1f))
                        WuppSwitch(checked = avatarWatchAlerts, onCheckedChange = onToggleAvatarWatchAlerts)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Keep vault private (app storage)", color = colors.textPrimary, fontSize = WuppTextSize.Body, modifier = Modifier.weight(1f))
                        WuppSwitch(checked = vaultPrivateStorage, onCheckedChange = onToggleVaultPrivateStorage)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Fetch only selected contacts", color = colors.textPrimary, fontSize = WuppTextSize.Body, modifier = Modifier.weight(1f))
                        WuppSwitch(checked = avatarSelectedOnly, onCheckedChange = onSetAvatarSelectedOnly)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { showSettings = false; onOpenSelectedPicker() }) {
                            Text("Selected (${avatarSelectedJids.size})", fontSize = WuppTextSize.Label)
                        }
                        OutlinedButton(onClick = { showSettings = false; onOpenExcludedPicker() }) {
                            Text("Excluded (${avatarExcludedJids.size})", fontSize = WuppTextSize.Label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSettings = false }) { Text("Done", color = colors.accentGreen) } }
        )
    }
    if (showGroupPicker) {
        GroupPickerDialog(
            groups = availableGroups,
            onPick = { g -> showGroupPicker = false; onFetchGroupAvatars(g) },
            onDismiss = { showGroupPicker = false }
        )
    }
    detailJid?.let { jid ->
        AvatarTimelineDialog(jid = jid, onDismiss = { detailJid = null }, onExportFileToGallery = onExportFileToGallery)
    }
}

@Composable
private fun AvatarContactRow(
    c: AvatarContactSummary,
    watched: Boolean,
    onToggleWatch: () -> Unit,
    onClick: () -> Unit
) {
    val colors = LocalWaColors.current
    val mono = LocalWaMonoFamily.current
    val bmp by produceState<ImageBitmap?>(initialValue = null, c.latestPath) {
        value = withContext(Dispatchers.IO) {
            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            BitmapFactory.decodeFile(c.latestPath, opts)?.asImageBitmap()
        }
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.appSurface),
        shape = RoundedCornerShape(WuppRadius.Large),
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp!!,
                    contentDescription = c.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(46.dp).clip(CircleShape)
                )
            } else {
                Box(modifier = Modifier.size(46.dp).clip(CircleShape).background(colors.pillActiveBg))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    c.name,
                    color = colors.textPrimary,
                    fontSize = WuppTextSize.Body,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    listOfNotNull(
                        c.pn.takeIf { it.isNotBlank() }?.let { "+$it" },
                        c.jid.substringBefore("@")
                    ).joinToString(" · "),
                    color = colors.textSecondary,
                    fontSize = WuppTextSize.Label,
                    fontFamily = mono,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${c.versionCount} version${if (c.versionCount == 1) "" else "s"} · last change ${formatVaultDate(c.lastChangeAt)}",
                    color = colors.textSecondary,
                    fontSize = WuppTextSize.Caption
                )
            }
            IconButton(onClick = onToggleWatch) {
                Icon(
                    imageVector = if (watched) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    contentDescription = "Watch",
                    tint = if (watched) colors.accentGreen else colors.textSecondary
                )
            }
        }
    }
}

@Composable
private fun AvatarTimelineDialog(
    jid: String,
    onDismiss: () -> Unit,
    onExportFileToGallery: (File, String, String) -> Unit = { _, _, _ -> }
) {
    val context = LocalContext.current
    val colors = LocalWaColors.current
    val mono = LocalWaMonoFamily.current
    val clipboard = LocalClipboardManager.current
    var rows by remember(jid) { mutableStateOf<List<VaultAvatarEntity>>(emptyList()) }
    var history by remember(jid) { mutableStateOf<List<ProfileHistoryEntity>>(emptyList()) }
    LaunchedEffect(jid) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val dao = WaUiDatabase.getInstance(context).waDao()
                dao.getVaultAvatarsForJid(jid) to dao.getProfileHistoryForJid(jid)
            }.getOrNull()
        }
        if (loaded != null) {
            rows = loaded.first
            history = loaded.second
        }
    }
    val first = rows.firstOrNull()
    val last = rows.lastOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.elevatedBar,
        title = {
            Text(
                text = last?.displayName?.takeIf { it.isNotBlank() } ?: jid.substringBefore("@"),
                color = colors.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = WuppTextSize.Title
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    listOfNotNull(
                        last?.pn?.takeIf { it.isNotBlank() }?.let { "+$it" },
                        jid
                    ).joinToString(" · "),
                    color = colors.textSecondary,
                    fontSize = WuppTextSize.Label,
                    fontFamily = mono
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { clipboard.setText(AnnotatedString(jid)) }) { Text("Copy JID", fontSize = WuppTextSize.Label) }
                    if (!last?.pn.isNullOrBlank()) {
                        TextButton(onClick = { clipboard.setText(AnnotatedString(last?.pn.orEmpty())) }) { Text("Copy PN", fontSize = WuppTextSize.Label) }
                    }
                    if (last != null) {
                        TextButton(onClick = {
                            runCatching {
                                val f = File(last.filePath)
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = guessVaultMimeType(f)
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(send, "Share avatar"))
                            }
                        }) { Text("Share", fontSize = WuppTextSize.Label) }
                    }
                }
                if (first != null && last != null && rows.size > 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("First seen" to first, "Latest" to last).forEach { (label, row) ->
                            val bmp by produceState<ImageBitmap?>(initialValue = null, row.filePath) {
                                value = withContext(Dispatchers.IO) {
                                    decodeBoundedBitmap(row.filePath)?.asImageBitmap()
                                }
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(label, color = colors.textSecondary, fontSize = WuppTextSize.Caption)
                                bmp?.let { b ->
                                    Image(
                                        bitmap = b,
                                        contentDescription = label,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(WuppRadius.Medium))
                                    )
                                }
                                Text(formatVaultDate(row.capturedAt), color = colors.textSecondary, fontSize = WuppTextSize.Caption)
                            }
                        }
                    }
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().height(230.dp)) {
                    items(rows, key = { it.id }) { r ->
                        val bmp by produceState<ImageBitmap?>(initialValue = null, r.filePath) {
                            value = withContext(Dispatchers.IO) {
                                val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                                BitmapFactory.decodeFile(r.filePath, opts)?.asImageBitmap()
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp!!,
                                    contentDescription = r.displayName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(WuppRadius.Small))
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = formatVaultDate(r.capturedAt) + if (r.id == first?.id) " · FIRST SEEN" else "",
                                    color = if (r.id == first?.id) colors.accentGreen else colors.textPrimary,
                                    fontSize = WuppTextSize.Label,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${r.source} · ${r.width}×${r.height} · ${r.sha256.take(12)}",
                                    color = colors.textSecondary,
                                    fontSize = WuppTextSize.Caption,
                                    fontFamily = mono
                                )
                            }
                        }
                    }
                    items(history, key = { "h" + it.id }) { h ->
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                            Text(
                                text = "Profile snapshot · ${formatVaultDate(h.capturedAt)}",
                                color = colors.textSecondary,
                                fontSize = WuppTextSize.Caption
                            )
                            if (h.contactName.isNotBlank()) {
                                Text("Name: ${h.contactName}", color = colors.textPrimary, fontSize = WuppTextSize.Label)
                            }
                            if (h.aboutText.isNotBlank()) {
                                Text("About: ${h.aboutText}", color = colors.textPrimary, fontSize = WuppTextSize.Label)
                            }
                        }
                    }
                }
                last?.let { m ->
                    val detailLines = listOfNotNull(
                        "Pushname: ${m.pushname}".takeIf { m.pushname.isNotBlank() },
                        "About: ${m.aboutText}".takeIf { m.aboutText.isNotBlank() },
                        "Groups: ${m.groups}".takeIf { m.groups.isNotBlank() },
                        "Source: ${m.source} · ${m.width}×${m.height} · ${formatFileBytes(m.sizeBytes)}",
                        "SHA-256: ${m.sha256}",
                        "EXIF: ${m.exif}".takeIf { m.exif.isNotBlank() }
                    )
                    detailLines.forEach { line ->
                        Text(line, color = colors.textSecondary, fontSize = WuppTextSize.Caption, fontFamily = mono)
                    }
                }
            }
        },
        confirmButton = {
            Row {
                if (last != null) {
                    TextButton(onClick = {
                        val f = File(last.filePath)
                        onExportFileToGallery(f, f.name, guessVaultMimeType(f))
                    }) { Text("Save", color = colors.accentGreen) }
                }
                TextButton(onClick = onDismiss) { Text("Close", color = colors.accentGreen) }
            }
        }
    )
}

@Composable
private fun SharedAvatarsDialog(rows: List<SharedAvatarHashRow>, onDismiss: () -> Unit) {
    val colors = LocalWaColors.current
    val mono = LocalWaMonoFamily.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.elevatedBar,
        title = { Text("Shared profile photos", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = WuppTextSize.Title) },
        text = {
            if (rows.isEmpty()) {
                Text("No identical photos across different accounts.", color = colors.textSecondary, fontSize = WuppTextSize.Label)
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().height(280.dp)) {
                    items(rows, key = { it.sha256 }) { r ->
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text("${r.jidCount} accounts · ${r.sha256.take(16)}", color = colors.accentGreen, fontSize = WuppTextSize.Label, fontWeight = FontWeight.SemiBold, fontFamily = mono)
                            r.jids.split(",").forEach { j ->
                                Text(j.trim(), color = colors.textSecondary, fontSize = WuppTextSize.Caption, fontFamily = mono)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = colors.accentGreen) } }
    )
}

@Composable
private fun GroupPickerDialog(
    groups: List<Pair<String, String>>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalWaColors.current
    val mono = LocalWaMonoFamily.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(groups, query) {
        val q = query.trim().lowercase()
        if (q.isBlank()) groups else groups.filter { (jid, name) ->
            name.lowercase().contains(q) || jid.substringBefore("@").contains(q)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.elevatedBar,
        title = { Text("Fetch group members", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = WuppTextSize.Title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Fetches the profile picture of every member of the chosen group into the avatar vault.",
                    color = colors.textSecondary,
                    fontSize = WuppTextSize.Label
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    leadingIcon = { Icon(Icons.Rounded.Search, null, tint = colors.textSecondary) },
                    placeholder = { Text("Search groups") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LazyColumn(modifier = Modifier.fillMaxWidth().height(260.dp)) {
                    items(filtered, key = { it.first }) { (jid, name) ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { onPick(jid) }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(name, color = colors.textPrimary, fontSize = WuppTextSize.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(jid.substringBefore("@"), color = colors.textSecondary, fontSize = WuppTextSize.Label, fontFamily = mono)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = colors.accentGreen) } }
    )
}

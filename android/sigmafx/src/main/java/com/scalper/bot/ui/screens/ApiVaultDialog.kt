package com.scalper.bot.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.scalper.bot.AppGraph
import com.scalper.bot.data.VaultField
import com.scalper.bot.data.VaultFormat
import com.scalper.bot.data.VaultStatus
import com.scalper.bot.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** What the user has typed for one venue. Held in memory only; never written to disk or saved-instance state. */
data class VaultDraft(val key: String = "", val secret: String = "", val extra: String = "")

/**
 * In-memory drafts for the API vault form, one per venue.
 *
 * Owned by the Assets screen (not by the dialog) so that closing the dialog by accident, or
 * switching between venues, never throws away what was typed.
 */
class VaultDrafts {
    var selectedVenue by mutableStateOf(VaultFormat.VENUES.first())
    private val drafts = mutableStateMapOf<String, VaultDraft>()

    fun get(venue: String): VaultDraft = drafts[VaultFormat.normalizeVenue(venue)] ?: VaultDraft()
    fun set(venue: String, draft: VaultDraft) { drafts[VaultFormat.normalizeVenue(venue)] = draft }
    fun clear(venue: String) { drafts.remove(VaultFormat.normalizeVenue(venue)) }
    fun clearAll() { drafts.clear() }
}

private data class VaultNotice(val message: String, val success: Boolean)
private data class SaveOutcome(val ok: Boolean, val error: String?, val notice: String?)

@Composable
fun ApiVaultDialog(drafts: VaultDrafts, onClose: () -> Unit) {
    val store = AppGraph.secureStore
    val scope = rememberCoroutineScope()
    var statuses by remember { mutableStateOf<Map<String, VaultStatus>>(emptyMap()) }
    var notice by remember { mutableStateOf<VaultNotice?>(null) }
    var saving by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmRemove by remember { mutableStateOf<String?>(null) }

    val venue = drafts.selectedVenue
    val venueKey = VaultFormat.normalizeVenue(venue)
    val draft = drafts.get(venue)
    val labels = VaultFormat.labels(venue)
    val status = statuses[venueKey] ?: VaultStatus.Empty
    val problem = VaultFormat.validate(venue, draft.key, draft.secret, draft.extra)
    val showProblem = venueKey in attempted

    // Keystore work is blocking, so it always runs off the main thread and never during composition.
    val refresh: () -> Unit = {
        scope.launch {
            statuses = withContext(Dispatchers.IO) { store?.snapshot() ?: emptyMap() }
        }
    }
    LaunchedEffect(Unit) { refresh() }

    val onSave: () -> Unit = save@{
        attempted = attempted + venueKey
        if (problem != null) {
            notice = VaultNotice(problem.message, false)
            return@save
        }
        if (store == null) {
            notice = VaultNotice("Secure vault is not initialized. Close and reopen the app, then try again.", false)
            return@save
        }
        val toSave = draft
        saving = true
        notice = null
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val ok = store.save(venue, toSave.key, toSave.secret, toSave.extra)
                SaveOutcome(ok, store.lastError, store.lastNotice)
            }
            if (outcome.ok) {
                drafts.clear(venue)
                attempted = attempted - venueKey
                val masked = VaultFormat.mask(toSave.key.trim())
                val extraNote = outcome.notice?.let { " $it" }.orEmpty()
                notice = VaultNotice("${VaultFormat.displayName(venue)} credentials saved and verified in Android Keystore ($masked).$extraNote", true)
            } else {
                notice = VaultNotice(outcome.error ?: "Credentials could not be saved. Please check the fields and try again.", false)
            }
            saving = false
            refresh()
        }
    }

    Dialog(
        onDismissRequest = { if (!saving) onClose() },
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = BgBlack) {
            Column(modifier = Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Key, contentDescription = null, tint = BullCyan, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Bitget API Vault",
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onClose, enabled = !saving) {
                        Icon(Icons.Default.Close, contentDescription = "Close vault", tint = TextPrimary)
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VaultFormat.VENUES.forEach { name ->
                            val selected = name == venue
                            val saved = statuses[VaultFormat.normalizeVenue(name)] is VaultStatus.Saved
                            Surface(
                                color = if (selected) BullCyan else SurfacePill,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.clickable(enabled = !saving) {
                                    drafts.selectedVenue = name
                                    notice = null
                                }
                            ) {
                                Text(
                                    text = if (saved) "✓ $name" else name,
                                    color = if (selected) BgBlack else TextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    VaultStatusCard(
                        venueName = VaultFormat.displayName(venue),
                        status = status,
                        enabled = !saving,
                        onRemove = { confirmRemove = venue }
                    )

                    VaultTextField(
                        value = draft.key,
                        onValueChange = { drafts.set(venue, draft.copy(key = it)) },
                        label = labels.first,
                        secret = false,
                        keyboardType = KeyboardType.Password,
                        error = problem?.takeIf { showProblem && it.field == VaultField.KEY }?.message,
                        enabled = !saving
                    )
                    VaultTextField(
                        value = draft.secret,
                        onValueChange = { drafts.set(venue, draft.copy(secret = it)) },
                        label = labels.second,
                        secret = true,
                        keyboardType = KeyboardType.Password,
                        error = problem?.takeIf { showProblem && it.field == VaultField.SECRET }?.message,
                        enabled = !saving
                    )
                    labels.third?.let { extraLabel ->
                        VaultTextField(
                            value = draft.extra,
                            onValueChange = { drafts.set(venue, draft.copy(extra = it)) },
                            label = extraLabel,
                            secret = venueKey == "bitget",
                            keyboardType = KeyboardType.Password,
                            error = problem?.takeIf { showProblem && it.field == VaultField.EXTRA }?.message,
                            enabled = !saving
                        )
                    }

                    Text(
                        "Use Trade + Read permissions only and leave withdrawals disabled. Credentials are encrypted with a device-bound Android Keystore key.",
                        color = TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )

                    notice?.let {
                        Text(
                            it.message,
                            color = if (it.success) BullCyan else BearRed,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Button(
                    onClick = onSave,
                    enabled = !saving,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = BgBlack),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).height(46.dp)
                ) {
                    if (saving) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = BgBlack)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (saving) "Saving…" else "Save Credentials", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    confirmRemove?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            containerColor = CardDark,
            title = { Text("Remove ${VaultFormat.displayName(target)} credentials?", color = TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "The encrypted key and secret are deleted from this device. You will need to enter them again to reconnect.",
                    color = TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRemove = null
                        saving = true
                        scope.launch {
                            val removed = withContext(Dispatchers.IO) { store?.clear(target) ?: false }
                            notice = if (removed) {
                                VaultNotice("${VaultFormat.displayName(target)} credentials removed from this device.", true)
                            } else {
                                VaultNotice("Could not remove the credentials. Please try again.", false)
                            }
                            saving = false
                            refresh()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BearRed, contentColor = Color.White)
                ) { Text("Remove", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = null }) { Text("Cancel", color = TextSecondary) }
            }
        )
    }
}

@Composable
private fun VaultStatusCard(venueName: String, status: VaultStatus, enabled: Boolean, onRemove: () -> Unit) {
    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (status) {
                is VaultStatus.Saved -> {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = BullCyan, modifier = Modifier.size(20.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("$venueName saved on this device", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        val whenSaved = status.savedAt?.let {
                            " • " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))
                        }.orEmpty()
                        Text("Key ${status.maskedKey}$whenSaved", color = TextSecondary, fontSize = 11.sp)
                    }
                    TextButton(onClick = onRemove, enabled = enabled) { Text("Remove", color = BearRed, fontSize = 12.sp) }
                }
                is VaultStatus.Unreadable -> {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = BearRed, modifier = Modifier.size(20.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("$venueName credentials can't be read", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(
                            "The device's secure key changed. Remove the old entry and enter the credentials again.",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    TextButton(onClick = onRemove, enabled = enabled) { Text("Remove", color = BearRed, fontSize = 12.sp) }
                }
                is VaultStatus.Empty -> {
                    Icon(Icons.Default.Key, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(20.dp))
                    Text("Nothing saved for $venueName yet.", color = TextSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun VaultTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    secret: Boolean,
    keyboardType: KeyboardType,
    error: String?,
    enabled: Boolean
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        label = { Text(label, color = TextSecondary, fontSize = 11.sp) },
        singleLine = true,
        isError = error != null,
        supportingText = error?.let { { Text(it, color = BearRed, fontSize = 11.sp) } },
        visualTransformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Next),
        trailingIcon = if (secret) {
            {
                IconButton(onClick = { visible = !visible }) {
                    Icon(
                        imageVector = if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = if (visible) "Hide $label" else "Show $label",
                        tint = TextSecondary
                    )
                }
            }
        } else null,
        shape = RoundedCornerShape(10.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = BgBlack,
            unfocusedContainerColor = BgBlack,
            focusedBorderColor = BullCyan,
            unfocusedBorderColor = SurfacePill,
            errorBorderColor = BearRed,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

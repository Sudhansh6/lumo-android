package com.sudhansh6.lumo

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DialerActivity : ComponentActivity() {
    private var number by mutableStateOf("")
    private var contactsGranted by mutableStateOf(false)
    private var showContacts by mutableStateOf(false)
    private var contactsPreview by mutableStateOf(false)
    private var callNotice by mutableStateOf<String?>(null)
    private var book by mutableStateOf(DialBook())

    private val requestContacts = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        contactsGranted = granted
        if (granted) { showContacts = true; loadBook() }
    }
    private val requestCall = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Permission is not consent to call. Require another tap, even after rotation or resume.
        callNotice = if (granted) "Tap Call to continue." else "Allow calls or use the system phone app."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersive()
        // This window contains real numbers and contacts; even a debug launch stays behind the keyguard.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        contactsGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        contactsPreview = BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_DEBUG_CONTACTS, false)
        number = prefill(intent)
        if (!contactsPreview) loadBook()
        setContent {
            LumoTheme {
                DialerScreen(
                    number = number,
                    suggestions = DialerSuggest.suggest(number, book),
                    contacts = book.contacts,
                    contactsGranted = contactsGranted,
                    showContacts = showContacts,
                    contactsPreview = contactsPreview,
                    onReturnToCall = if (CallSession.calls.isEmpty() || !holdsPhoneRole()) null else ({
                        startActivity(Intent(this, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    }),
                    callNotice = callNotice,
                    onNumberChanged = { number = it; callNotice = null },
                    onOpenContacts = { if (contactsGranted) showContacts = true else requestContacts.launch(Manifest.permission.READ_CONTACTS) },
                    onCloseContacts = { showContacts = false },
                    onRequestContacts = { requestContacts.launch(Manifest.permission.READ_CONTACTS) },
                    onSelectContact = { selected -> number = selected; showContacts = false; callNotice = null },
                    onCall = {
                        val result = LumoPhoneEntry.fromUserTap(this, number) {
                            requestCall.launch(Manifest.permission.CALL_PHONE)
                            true
                        }
                        callNotice = if (result == PhoneDispatch.UNAVAILABLE) "Couldn't start the call. Check the number or use the system phone app." else null
                    },
                    onSystemDialer = {
                        if (!LumoPhoneEntry.openSystem(this)) callNotice = "Couldn't open the system phone app."
                    },
                    onClose = { finish() }
                )
            }
        }
        if (BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_DEBUG_CONTACTS, false)) showContacts = true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        callNotice = null
        showContacts = false
        number = prefill(intent)
        if (BuildConfig.DEBUG) {
            contactsPreview = intent.getBooleanExtra(EXTRA_DEBUG_CONTACTS, false)
            if (contactsPreview) showContacts = true
        }
    }

    private fun loadBook() = lifecycleScope.launch { book = withContext(Dispatchers.IO) { DialerSuggest.load(applicationContext) } }

    private fun prefill(intent: Intent): String = intent.data
        ?.takeIf { it.scheme == "tel" && it.isOpaque && it.fragment == null }
        ?.schemeSpecificPart?.let(LumoPhoneEntry::canonical).orEmpty()

    private fun enableImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
        }
    }

    companion object {
        const val EXTRA_DEBUG_CONTACTS = "debug_contacts_preview"
    }
}

@Composable
private fun DialerScreen(
    number: String,
    suggestions: List<DialEntry>,
    contacts: List<DialEntry>,
    contactsGranted: Boolean,
    showContacts: Boolean,
    contactsPreview: Boolean,
    callNotice: String?,
    onReturnToCall: (() -> Unit)?,
    onNumberChanged: (String) -> Unit,
    onOpenContacts: () -> Unit,
    onCloseContacts: () -> Unit,
    onRequestContacts: () -> Unit,
    onSelectContact: (String) -> Unit,
    onCall: () -> Unit,
    onSystemDialer: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().background(LumoPalette.Canvas).verticalScroll(rememberScrollState()).padding(LumoSpace.inset),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(17.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Phone", style = LumoType.largeTitle, color = LumoPalette.Label, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("Close") }
        }
        if (onReturnToCall != null) LumoComponents.PillButton("Return to call", LumoComponents.PillVariant.Secondary, onReturnToCall)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = number,
            onValueChange = onNumberChanged,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Enter a number") },
            singleLine = true,
            textStyle = MaterialTheme.typography.headlineMedium.copy(color = LumoPalette.Text),
            shape = RoundedCornerShape(20.dp)
        )
        // Nothing typed: recent calls. Typing: matching numbers and names. A tap fills the number; only Call calls.
        if (suggestions.isNotEmpty()) Column(Modifier.fillMaxWidth()) {
            if (number.isBlank()) Text("Recent", style = LumoType.footnote, color = LumoPalette.Label2, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
            suggestions.forEach { entry ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onSelectContact(entry.number) }.padding(horizontal = 4.dp, vertical = 8.dp)) {
                    Text(entry.name.ifBlank { entry.number }, style = LumoType.headline, color = if (entry.missed) LumoPalette.Danger else LumoPalette.Label)
                    val detail = listOfNotNull(entry.number.takeIf { entry.name.isNotBlank() }, entry.lastCall?.let {
                        (if (entry.missed) "Missed · " else "") + DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                    }).joinToString(" · ")
                    if (detail.isNotEmpty()) Text(detail, style = LumoType.subhead, color = LumoPalette.Label2)
                }
            }
        }
        TextButton(onClick = onOpenContacts) { Text("Choose a contact", color = LumoPalette.TextMuted) }
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "+", "0", "⌫")
        keys.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { key ->
                    Surface(
                        modifier = Modifier.weight(1f).height(60.dp).clickable {
                            onNumberChanged(if (key == "⌫") number.dropLast(1) else number + key)
                        },
                        shape = RoundedCornerShape(18.dp),
                        color = LumoPalette.Surface
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(key, style = MaterialTheme.typography.titleLarge, color = LumoPalette.Text)
                        }
                    }
                }
            }
        }
        Button(onClick = onCall, enabled = number.isNotBlank(), modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(18.dp)) {
            Text("Call", style = MaterialTheme.typography.titleMedium)
        }
        if (callNotice != null) Text(callNotice, style = LumoType.subhead, color = LumoPalette.Label2)
        TextButton(onClick = onSystemDialer) { Text("System phone app", style = LumoType.headline, color = LumoPalette.Tint) }
    }
    if (showContacts) {
        ContactPickerDialog(contacts, contactsGranted, contactsPreview, onRequestContacts, onCloseContacts, onSelectContact)
    }
}

@Composable
private fun ContactPickerDialog(
    contacts: List<DialEntry>,
    permissionGranted: Boolean,
    preview: Boolean,
    onRequestPermission: () -> Unit,
    onClose: () -> Unit,
    onSelect: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onClose) {
        Surface(shape = RoundedCornerShape(26.dp), color = LumoPalette.InkRaised, modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp).heightIn(max = 660.dp)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Contacts", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("Done") }
                }
                if (preview) {
                    Text("Debug preview · personal contacts are hidden.", style = MaterialTheme.typography.bodyMedium, color = LumoPalette.TextMuted)
                } else if (!permissionGranted) {
                    Text("Allow contact access to find a person by name.", style = MaterialTheme.typography.bodyMedium, color = LumoPalette.TextMuted)
                    Button(onClick = onRequestPermission) { Text("Allow contacts") }
                } else {
                    OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(), placeholder = { Text("Search contacts") }, singleLine = true)
                    val filtered = if (query.isBlank()) contacts else contacts.filter { DialerSuggest.matches(query, it) }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        items(filtered, key = { it.number }) { contact ->
                            Surface(modifier = Modifier.fillMaxWidth().clickable { onSelect(contact.number) }, shape = RoundedCornerShape(16.dp), color = LumoPalette.Surface) {
                                Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(contact.name.ifBlank { "Unknown contact" }, style = MaterialTheme.typography.titleSmall)
                                    Text(contact.number, style = MaterialTheme.typography.bodySmall, color = LumoPalette.TextMuted)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

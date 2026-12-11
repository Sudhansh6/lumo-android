package com.sudhansh6.lumo

/** Only the whole imperative is executable. The much wider privacy boundary is not an intent classifier. */
internal sealed interface AskPhoneIntent {
    data class Name(val value: String) : AskPhoneIntent
    data class Number(val value: String) : AskPhoneIntent
    data object Open : AskPhoneIntent
    data object Unclear : AskPhoneIntent
}

internal object AskPhoneParser {
    // Phone-number structure is a privacy boundary, not a guess about calling intent.
    private val digits = Regex("(?:[0-9][ ()+.-]*){7}")
    fun privateText(text: String) = number(text) != null || digits.containsMatchIn(text)
    private val plain = Regex("\\+?(?:[0-9]+(?:[ .-][0-9]+)*|(?:[0-9]+[ .-]?)?\\([0-9]+\\)(?:[ .-]?[0-9]+(?:[ .-][0-9]+)*)?)")

    fun number(raw: String): String? {
        if (raw.length !in 2..40 || !plain.matches(raw)) return null
        val n = raw.filter { it in '0'..'9' }; if (n.length !in 2..15) return null
        return if (raw.startsWith('+')) "+$n" else n
    }

}

/** The local provider's identity, not a name, result rank or a Search index row. */
internal data class AskPhoneContact(val row: Long, val contact: Long, val lookupKey: String, val name: String, val number: String)
internal interface AskPhoneDevice {
    fun deviceBlock(): AskPhoneBlock?
    fun contactsBlock(): AskPhoneBlock?
    fun elapsed(): Long
    /** All exact display-name/first-name matches, or null if the read was incomplete/unsafe. Never a truncated list. */
    suspend fun matches(name: String): List<AskPhoneContact>?
    fun open(): Boolean
    fun call(number: String): PhoneDispatch
}

internal sealed interface AskPhoneStep {
    data class Message(val text: String) : AskPhoneStep
    data class Keypad(val text: String) : AskPhoneStep
    data class Choose(val query: String, val rows: List<AskPhoneContact>) : AskPhoneStep
    data class Review(val number: String, val choices: Choose? = null, val row: AskPhoneContact? = null) : AskPhoneStep
}

/** Fixed local receipts. Only contact lookup failures keep the existing Open Phone recovery. */
internal enum class AskPhoneBlock(val text: String, private val keypad: Boolean = false) {
    HANDOFF("Calls can’t start from Search or other handoffs. Type the call request directly in Agent."),
    REUSED_TEXT("Calls can’t start from reused text. Clear the Agent field and type a new call request."),
    FOCUS("Calls aren’t available inside a Focus. Leave the Focus and type the request in Agent."),
    TEST_DATA("Agent can’t start calls while Test data is on. Turn it off and ask again."),
    TEST_REQUEST("Test requests can’t start calls. Type a new request in Agent without the test label."),
    LOCKED("Unlock your phone, then type the call request again in Agent."),
    SCREEN_OFF("Wake and unlock your phone, then ask again."),
    CALL_POLICY("Lumo’s rules don’t allow calls from Agent. Use Phone directly."),
    UNAVAILABLE("Couldn’t verify that Agent can start a call. Open Phone directly or try again."),
    CONTACTS_PERMISSION("Lumo doesn’t have Android Contacts permission. Allow Contacts in Android settings or open Phone to enter a number.", true),
    READ_POLICY("Lumo’s rules don’t allow Agent to read Contacts. Open Phone to enter a number.", true),
    INCOMPLETE("Couldn’t verify every matching number. Open Phone to choose a contact.", true),
    NO_MATCH("No matching phone number. Use the name as saved in Contacts, or open Phone to enter a number.", true),
    CHANGED("The contact choices changed. Ask again or choose a contact in Phone.", true),
    CLOSED("Call review closed. Ask again for a new review."),
    TIMEOUT("Call review timed out. Ask again for a new review."),
    INVALID_NUMBER("Couldn’t verify the number. Type a new call request in Agent.");

    fun step() = if (keypad) AskPhoneStep.Keypad(text) else AskPhoneStep.Message(text)
}

internal class AskPhone(private val device: AskPhoneDevice) {
    fun blocked(): AskPhoneBlock? = try {
        device.deviceBlock() ?: if (ActionPolicy.decide(ActionPolicy.PLACE_CALL) != ActionDisposition.APPROVE) AskPhoneBlock.CALL_POLICY else null
    } catch (_: RuntimeException) { AskPhoneBlock.UNAVAILABLE }
    private suspend fun read(name: String) = try { device.matches(name) }
        catch (c: kotlinx.coroutines.CancellationException) { throw c }
        catch (_: RuntimeException) { null }
    fun elapsed() = device.elapsed()
    suspend fun prepare(intent: AskPhoneIntent): AskPhoneStep {
        blocked()?.let { return it.step() }
        return when (intent) {
            AskPhoneIntent.Open -> AskPhoneStep.Keypad("Open the Lumo keypad.")
            AskPhoneIntent.Unclear -> AskPhoneStep.Message("To call, type “Call” followed by one contact name or phone number.")
            is AskPhoneIntent.Number -> AskPhoneStep.Review(intent.value)
            is AskPhoneIntent.Name -> {
                device.contactsBlock()?.let { return it.step() }
                val rows = read(intent.value)
                (blocked() ?: device.contactsBlock())?.let { return it.step() }
                when {
                    rows == null -> AskPhoneBlock.INCOMPLETE.step()
                    rows.isEmpty() -> AskPhoneBlock.NO_MATCH.step()
                    else -> AskPhoneStep.Choose(intent.value, rows).let { list -> rows.singleOrNull()?.let { AskPhoneStep.Review(it.number, list, it) } ?: list }
                }
            }
        }
    }

    /** Called only after consuming a named native Call button. Check identity and the whole choice set again. */
    suspend fun confirm(review: AskPhoneStep.Review, reviewBlock: () -> AskPhoneBlock?): AskPhoneStep {
        (reviewBlock() ?: blocked())?.let { return it.step() }
        if (review.choices != null) {
            device.contactsBlock()?.let { return it.step() }
            val live = read(review.choices.query)
            (reviewBlock() ?: blocked() ?: device.contactsBlock())?.let { return it.step() }
            if (live == null) return AskPhoneBlock.INCOMPLETE.step()
            if (live.toSet() != review.choices.rows.toSet() || review.row !in live || review.row?.number != review.number) return AskPhoneBlock.CHANGED.step()
        }
        (reviewBlock() ?: blocked())?.let { return it.step() }
        if (AskPhoneParser.number(review.number) != review.number) return AskPhoneBlock.INVALID_NUMBER.step()
        return AskPhoneStep.Message(when (device.call(review.number)) {
            PhoneDispatch.SUBMITTED -> "Call request submitted."
            PhoneDispatch.KEYPAD -> "Finish placing the call in Phone."
            PhoneDispatch.SYSTEM_DIALER -> "Tap Call in the system dialer to continue."
            PhoneDispatch.UNAVAILABLE -> "Couldn’t submit the call. Open Phone to try again."
        })
    }
    fun open() = blocked()?.step() ?: AskPhoneStep.Message(if (device.open()) "Opened Phone." else "Couldn’t open Phone.")
    companion object {
        const val REVIEW_MS = 60_000L
    }
}

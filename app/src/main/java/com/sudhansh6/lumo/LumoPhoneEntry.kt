package com.sudhansh6.lumo

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager

internal enum class PhoneDispatch { SUBMITTED, KEYPAD, SYSTEM_DIALER, UNAVAILABLE }

internal object LumoPhoneEntry {
    fun component(context: Context) = ComponentName(context, DialerActivity::class.java)

    /** Navigation only. An explicit component keeps this independent of the user's default dialer. */
    fun open(context: Context, number: String? = null): Boolean {
        val digits = number?.let { canonical(it) ?: return false }
        return startUnlocked(context, Intent(Intent.ACTION_DIAL).setComponent(component(context)).apply {
            if (digits != null) data = Uri.fromParts("tel", digits, null)
        })
    }

    /** Accept common display punctuation, never reinterpret URI syntax, service codes or post-dial digits. */
    fun canonical(number: String): String? {
        if (number.length !in 1..64) return null
        val display = number.trim(' ')
        if (!phoneDisplay.matches(display)) return null
        val digits = display.filter { it == '+' || it in '0'..'9' }
        return digits.takeIf { it.removePrefix("+").length in 1..15 }
    }

    // No leading minus (the call log uses negative sentinels), embedded plus, or unbalanced parentheses.
    private val phoneDisplay = Regex("\\+?(?:[0-9]++|\\([0-9]++\\))(?:[ .-]?(?:[0-9]++|\\([0-9]++\\)))*")

    /** A reviewed user tap; SUBMITTED means Telecom accepted the request, not that a call connected. */
    fun confirmCall(context: Context, number: String): PhoneDispatch =
        fromUserTap(context, number) { open(context, it) }

    /** The keypad supplies its own permission affordance so a denial never launches another keypad. */
    @SuppressLint("MissingPermission") // dispatch checks hasAccess before submit and handles revocation at placeCall.
    fun fromUserTap(context: Context, number: String, onMissingAccess: (String) -> Boolean): PhoneDispatch =
        dispatch(number,
            unlocked = { !context.phoneLocked() },
            emergency = { context.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(it) },
            hasAccess = { context.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED },
            keypad = onMissingAccess,
            systemDial = { openSystem(context, it) },
            submit = { digits ->
                val telecom = context.getSystemService(TelecomManager::class.java)
                if (telecom == null) false else {
                    telecom.placeCall(Uri.fromParts("tel", digits, null), Bundle())
                    true
                }
            })

    internal fun dispatch(number: String, unlocked: () -> Boolean, emergency: (String) -> Boolean?,
                          hasAccess: () -> Boolean, keypad: (String) -> Boolean,
                          systemDial: (String) -> Boolean, submit: (String) -> Boolean): PhoneDispatch {
        val digits = canonical(number) ?: return PhoneDispatch.UNAVAILABLE
        return try {
            if (!unlocked()) return PhoneDispatch.UNAVAILABLE
            val isEmergency = if (digits == "112" || digits == "911") true else try { emergency(digits) } catch (_: RuntimeException) { null }
            when {
                !unlocked() -> PhoneDispatch.UNAVAILABLE
                isEmergency == true -> if (systemDial(digits)) PhoneDispatch.SYSTEM_DIALER else PhoneDispatch.UNAVAILABLE
                // Short network/service codes are not ordinary subscriber numbers.
                digits.removePrefix("+").length < 6 -> PhoneDispatch.UNAVAILABLE
                !hasAccess() -> if (keypad(digits)) PhoneDispatch.KEYPAD else PhoneDispatch.UNAVAILABLE
                isEmergency == null || !unlocked() -> PhoneDispatch.UNAVAILABLE
                else -> try {
                    if (submit(digits)) PhoneDispatch.SUBMITTED else PhoneDispatch.UNAVAILABLE
                } catch (_: SecurityException) {
                    // Access can disappear between the check and Telecom. Never retry submission.
                    if (unlocked() && keypad(digits)) PhoneDispatch.KEYPAD else PhoneDispatch.UNAVAILABLE
                }
            }
        } catch (_: RuntimeException) { PhoneDispatch.UNAVAILABLE }
    }

    /** Deliberate handoff to the preinstalled phone UI, never an implicit intent back to ourselves. */
    fun openSystem(context: Context, number: String? = null): Boolean {
        val digits = number?.let { canonical(it) ?: return false }.orEmpty()
        val system = try { context.getSystemService(TelecomManager::class.java)?.systemDialerPackage }
                     catch (_: RuntimeException) { null }
        if (system.isNullOrBlank() || system == context.packageName) return false
        return startUnlocked(context, Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", digits, null)).setPackage(system))
    }

    private fun startUnlocked(context: Context, intent: Intent): Boolean = try {
        if (context.phoneLocked()) false else {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }
    } catch (_: RuntimeException) { false }
}

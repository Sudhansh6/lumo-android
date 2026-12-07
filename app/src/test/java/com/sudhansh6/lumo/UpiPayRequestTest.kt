package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpiPayRequestTest {
    private val pay = "upi://pay?pa=Cafe.42%40okbank"

    @Test fun reviewAndHandoffUseTheSameExactFields() {
        val qr = "$pay&pn=Caf%C3%A9%20Test&am=123.40&cu=INR&tn=Table%203&mc=5812&tr=Demo-123&tid=Test_7"
        val r = requireNotNull(UpiPayRequest.parse(qr))
        assertEquals("Cafe.42@okbank", r.address)
        assertEquals("Café Test", r.name)
        assertEquals("123.40", r.amount)
        assertEquals("INR", r.currency)
        assertEquals("Table 3", r.note)
        assertEquals(qr, r.handoffUri())
        assertEquals(qr, UpiPayRequest.parse(r.handoffUri())?.handoffUri())
    }

    @Test fun openAmountDoesNotInventAnAmountOrCurrency() {
        val r = requireNotNull(UpiPayRequest.parse("UPI://PAY?pa=Cafe.42@okbank"))
        assertNull(r.name)
        assertNull(r.amount)
        assertNull(r.currency)
        assertEquals(pay, r.handoffUri())
        assertEquals("INR", UpiPayRequest.parse("$pay&cu=INR")?.currency)
        assertEquals("0.01", UpiPayRequest.parse("$pay&am=0.01&cu=INR")?.amount)
    }

    @Test fun onlyOneTimeUpiPayAuthorityAndEmptyPathAreAccepted() {
        listOf("https://pay?pa=demo@okbank", "intent://pay?pa=demo@okbank", "paytm://pay?pa=demo@okbank",
            "upi:pay?pa=demo@okbank", "upi://mandate?pa=demo@okbank", "upi://collect?pa=demo@okbank",
            "upi://pay/mandate?pa=demo@okbank", "upi://pay/?pa=demo@okbank", "upi://pay:80?pa=demo@okbank",
            "upi://other@pay?pa=demo@okbank", "upi://p%61y?pa=demo@okbank", "$pay#", "$pay#x",
            " $pay", "$pay\n", "upi://pay", "upi://pay?pn=Cafe", "upi://pay?pa=no-handle", "upi://pay?pa=a@b@c",
            "upi://pay?pa=t%2Ffoo@okbank", "$pay&pn=${"x".repeat(2048)}").forEach { assertNull(it.take(100), UpiPayRequest.parse(it)) }
    }

    @Test fun rejectsUnknownOrAmbiguouslyEncodedFieldsRatherThanDroppingThem() {
        listOf("url=https%3A%2F%2Fexample.invalid", "mam=10", "mode=13", "recur=MONTHLY", "sign=abc", "orgid=001",
            "package=net.one97.paytm", "action=pay", "pa=other@okbank", "PA=other@okbank", "p%61=other@okbank",
            "pn=First&pn=Second", "cu=INR&cu=INR", "am=1&am=2&cu=INR", "pn=One+Two", "pn=%ff", "pn=%2",
            "pn=%E2%80%AE99", "pn=Cafe%0a123", "pn=%20Cafe", "pn=Cafe%20", "pn=A%26am%3d100", "tn=%250A",
            "tr=bad%2Fref", "mc=12345", "pn=", "", "pn=Cafe&&mc=0000").forEach {
            assertNull(it, UpiPayRequest.parse("$pay&$it"))
        }
    }

    @Test fun rejectsAmbiguousDecimalsAndCurrencies() {
        listOf("0", "0.00", "00.50", "1.", ".50", "123456789", "1.234", "-1", "1e3", "%2B1", "5,00",
            "NaN", "Infinity").forEach { assertNull(it, UpiPayRequest.parse("$pay&am=$it&cu=INR")) }
        assertNull(UpiPayRequest.parse("$pay&am=25"))
        listOf("USD", "inr", "INR%20", "", "%49%4E%52%00").forEach { assertNull(it, UpiPayRequest.parse("$pay&am=1&cu=$it")) }
        assertNotNull(UpiPayRequest.parse("$pay&am=99999999.99&cu=INR"))
    }

    @Test fun appCuesNeverAcceptTheShellItselfComponentsOrLinks() {
        val self = "com.example.launcher"
        val app = SkillAction("open", label = "[Test] Open app", target = "com.example.map")
        assertTrue(LauncherCueActions.allowed(app, self))
        listOf(self, "", "com.example.map/.Hidden", "https://example.invalid", "intent://scan", "com.example.*", "bad name")
            .forEach { assertFalse(it, LauncherCueActions.allowed(app.copy(target = it), self)) }
        assertFalse(LauncherCueActions.allowed(app.copy(tool = "ask"), self))
        assertFalse(LauncherCueActions.allowed(app.copy(tool = "scan"), self))
        assertTrue(LauncherCueActions.allowed(app.copy(tool = "scan", target = "gpay"), self))
    }

    @Test fun onlyFixedSupportedPackagesCanBeOfferedAndPreferenceIsNotAnImplicitSelection() {
        assertEquals(setOf("net.one97.paytm", "com.google.android.apps.nbu.paisa.user", "com.phonepe.app"), UpiHandler.entries.map { it.pkg }.toSet())
        val choices = UpiHandler.choices("gpay") { it != UpiHandler.PHONEPE }
        assertEquals(listOf(UpiHandler.GPAY, UpiHandler.PAYTM), choices)
        assertEquals(listOf(UpiHandler.PHONEPE), UpiHandler.choices("paytm") { it == UpiHandler.PHONEPE })
        assertTrue(UpiHandler.choices("gpay") { false }.isEmpty())
    }
}

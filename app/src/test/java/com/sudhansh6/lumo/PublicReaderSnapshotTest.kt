package com.sudhansh6.lumo

import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicReaderSnapshotTest {
    @Test fun onlyExactAnonymousCanonicalTargets() {
        assertNotNull(PublicReaderSnapshot.target("https://www.iana.org/domains"))
        listOf("http://www.iana.org/", "https://www.iana.org:9443/", "https://www.iana.org/?token=synthetic",
            "https://www.iana.org/#anchor", "https://user@www.iana.org/", "https://127.0.0.1/",
            "https://[::1]/", "https://machine.local/", "https://www.iana.org/account",
            "https://www.iana.org/%61ccount", "https://www.iana.org/../domains",
            "https://www.iana.org/other/SIGN-IN", "https://chatgpt.com/").forEach {
            assertNull(it, PublicReaderSnapshot.target(it))
        }
    }

    @Test fun rejectsNonPublicOrUntestedAddresses() {
        assertTrue(PublicReaderSnapshot.publicAddress(InetAddress.getByName("8.8.8.8")))
        listOf("0.1.2.3", "10.1.2.3", "100.100.1.2", "127.0.0.1", "169.254.169.254", "172.16.1.2",
            "192.168.1.2", "192.0.2.10", "198.18.1.2", "198.51.100.10", "203.0.113.10", "239.1.2.3",
            "::1", "fc00::1", "2606:4700:4700::1111").forEach {
            assertFalse(it, PublicReaderSnapshot.publicAddress(InetAddress.getByName(it)))
        }
    }

    @Test fun browserProofIsSmallTypedAndReadOnly() {
        val good = """{"version":1,"recipe":{"primary":{"row":"main .row","title":"h2","link":"a"}},"verified":3}"""
        assertNotNull(ReaderBrowserProof.decode(good))
        assertNull(ReaderBrowserProof.decode(good.replace("h2", "*")))
        assertNull(ReaderBrowserProof.decode(good.replace("3}", "2}")))
        assertNull(ReaderBrowserProof.decode(good.replace("3}", "51}")))
        assertNull(ReaderBrowserProof.decode(good.replace("3}", "3,\"body\":\"untrusted\"}")))
    }
}

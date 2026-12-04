package org.example.sipbridge

import org.example.sipbridge.sip.SipUriValidator
import org.junit.Assert.*
import org.junit.Test

class SipUriValidatorTest {
    @Test fun normalizesBareSipAddress() { assertEquals("sip:alice@example.com", SipUriValidator.normalize("alice@example.com")) }
    @Test fun preservesSipAndSipsSchemes() {
        assertEquals("sip:3333@sip2sip.info", SipUriValidator.normalize("sip:3333@sip2sip.info"))
        assertEquals("sips:alice@example.com", SipUriValidator.normalize("sips:alice@example.com"))
    }
    @Test fun preservesUriParameters() {
        assertEquals("sips:alice@example.com;transport=tcp", SipUriValidator.normalize("sips:alice@example.com;transport=tcp"))
    }
    @Test fun rejectsTelephoneOnlyAndEmergencyUris() {
        assertNull(SipUriValidator.normalize("12345"))
        assertNull(SipUriValidator.normalize("tel:112"))
    }
    @Test fun rejectsWhitespaceAndMalformedAddresses() {
        assertNull(SipUriValidator.normalize("hello world"))
        assertNull(SipUriValidator.normalize("@example.com"))
        assertNull(SipUriValidator.normalize("alice@"))
    }

    @Test fun completesBareExtensionWithAccountDomain() {
        assertEquals("sip:3333@sip2sip.info", SipUriValidator.normalizeForAccount("3333", "sip2sip.info"))
        assertEquals("sip:bob@example.org", SipUriValidator.normalizeForAccount("bob@example.org", "sip2sip.info"))
    }
    @Test fun neverCompletesEmergencyOrTelNumbers() {
        assertNull(SipUriValidator.normalizeForAccount("112", "sip2sip.info"))
        assertNull(SipUriValidator.normalizeForAccount("911", "sip2sip.info"))
        assertNull(SipUriValidator.normalizeForAccount("tel:3333", "sip2sip.info"))
    }
    @Test fun percentEncodedTelecomAddressMustBeDecodedByCaller() {
        // Telecom hands the ConnectionService Uri.fromParts("sip", "3333@sip2sip.info", null), whose
        // toString() is "sip:3333%40sip2sip.info". Callers must use schemeSpecificPart (decoded).
        assertNull(SipUriValidator.normalize("sip:3333%40sip2sip.info"))
        assertEquals("sip:3333@sip2sip.info", SipUriValidator.normalize("sip:" + java.net.URLDecoder.decode("3333%40sip2sip.info", "UTF-8")))
    }
}

package com.eventrelay.common;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ContractsTest {
    @Test void destinationIsExact() {
        var policy = new TargetPolicy("https://example.org/path");
        assertTrue(policy.allows("https://example.org/path"));
        assertFalse(policy.allows("https://example.org/path/../admin"));
        assertFalse(policy.allows("https://example.org/path?redirect=x"));
        assertFalse(policy.allows("https://example.org@other.test/path"));
        assertThrows(IllegalArgumentException.class, () -> new TargetPolicy("http://localhost/"));
    }

    @Test void signatureBindsEveryField() {
        var signer = new Signing("k".repeat(32));
        String signature = signer.signature("one", "id", 123, "{}");
        // Independent Node.js createHmac fixture, using the displayed hex secret as UTF-8.
        assertEquals("v1=2e43b4baa7670514230a4948493590d75d111c74552a2addad58f65eb8b95525", signature);
        assertNotEquals(signature, signer.signature("two", "id", 123, "{}"));
        assertNotEquals(signature, signer.signature("one", "id2", 123, "{}"));
        assertNotEquals(signature, signer.signature("one", "id", 124, "{}"));
        assertNotEquals(signature, signer.signature("one", "id", 123, "{ }"));
        assertFalse(signer.toString().contains(signer.master()));
    }
}

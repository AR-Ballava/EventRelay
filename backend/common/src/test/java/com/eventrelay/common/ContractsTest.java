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
        assertNotEquals(signature, signer.signature("two", "id", 123, "{}"));
        assertNotEquals(signature, signer.signature("one", "id2", 123, "{}"));
        assertNotEquals(signature, signer.signature("one", "id", 124, "{}"));
        assertNotEquals(signature, signer.signature("one", "id", 123, "{ }"));
        assertFalse(signer.toString().contains(signer.master()));
    }
}

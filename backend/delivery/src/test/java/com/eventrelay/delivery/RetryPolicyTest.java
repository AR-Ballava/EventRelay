package com.eventrelay.delivery;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RetryPolicyTest {
    @Test void retriesOnlyTransientErrorsWithBoundedJitter() {
        for (int code : new int[]{0,408,425,429,500,503}) {
            for (int i = 0; i < 4; i++) {
                assertEquals("RETRY", RetryPolicy.status(code, i));
                int delay = RetryPolicy.delay(i);
                assertTrue(delay >= (2 << i) && delay <= (3 << i));
            }
            assertEquals("DEAD", RetryPolicy.status(code, 4));
        }
        for (int code : new int[]{-1,301,400,403,404}) assertEquals("DEAD", RetryPolicy.status(code, 0));
        assertEquals("DELIVERED", RetryPolicy.status(204, 4));
    }
}

package com.eventrelay.delivery;

import java.util.concurrent.ThreadLocalRandom;

final class RetryPolicy {
    static boolean transientFailure(int code) {
        return code == 0 || code == 408 || code == 425 || code == 429 || code >= 500;
    }

    static String status(int code, int priorFailures) {
        if (code >= 200 && code < 300) return "DELIVERED";
        return transientFailure(code) && priorFailures < 4 ? "RETRY" : "DEAD";
    }

    static int delay(int priorFailures) {
        int seconds = 2 << priorFailures;
        return seconds + ThreadLocalRandom.current().nextInt(1 + seconds / 2);
    }
}

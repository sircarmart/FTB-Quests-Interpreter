package com.curimz.ftbqinterpreter.core.service;

/**
 * Global request rate limiter: a token bucket refilled at {@code ratePerSecond} with a burst of
 * {@code max(1, ratePerSecond)} tokens. Used only by the single worker thread, but synchronized anyway.
 */
final class TokenBucket {

    private final double ratePerMilli;
    private final double capacity;
    private final TimeSource time;
    private double tokens;
    private long lastRefill;

    TokenBucket(double ratePerSecond, TimeSource time) {
        double rate = Math.max(0.01, ratePerSecond);
        this.ratePerMilli = rate / 1000.0;
        this.capacity = Math.max(1.0, rate);
        this.time = time;
        this.tokens = capacity;
        this.lastRefill = time.millis();
    }

    /** Blocks until one request may be sent. */
    synchronized void acquire() throws InterruptedException {
        while (true) {
            refill();
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return;
            }
            long wait = (long) Math.ceil((1.0 - tokens) / ratePerMilli);
            time.sleep(Math.max(1, wait));
        }
    }

    private void refill() {
        long now = time.millis();
        if (now > lastRefill) {
            tokens = Math.min(capacity, tokens + (now - lastRefill) * ratePerMilli);
            lastRefill = now;
        }
    }
}

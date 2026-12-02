package com.curimz.ftbqinterpreter.core.service;

/** Monotonic clock plus sleep, injectable so tests can run the rate limiter and back-off deterministically. */
public interface TimeSource {

    /** Monotonic milliseconds (arbitrary origin). */
    long millis();

    /** Sleeps the calling thread. */
    void sleep(long millis) throws InterruptedException;

    TimeSource SYSTEM = new TimeSource() {
        @Override
        public long millis() {
            return System.nanoTime() / 1_000_000L;
        }

        @Override
        public void sleep(long millis) throws InterruptedException {
            if (millis > 0) {
                Thread.sleep(millis);
            }
        }
    };
}

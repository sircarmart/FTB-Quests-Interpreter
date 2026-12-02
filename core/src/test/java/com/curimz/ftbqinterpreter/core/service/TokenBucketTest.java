package com.curimz.ftbqinterpreter.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.curimz.ftbqinterpreter.core.service.ServiceFakes.ManualTime;
import org.junit.jupiter.api.Test;

class TokenBucketTest {

    @Test
    void burstThenSteadyRate() throws Exception {
        ManualTime time = new ManualTime();
        TokenBucket bucket = new TokenBucket(2.0, time);
        bucket.acquire();
        bucket.acquire();
        assertEquals(0, time.slept);
        bucket.acquire();
        assertEquals(500, time.slept);
        bucket.acquire();
        assertEquals(1000, time.slept);
    }

    @Test
    void refillsWhileIdleUpToCapacity() throws Exception {
        ManualTime time = new ManualTime();
        TokenBucket bucket = new TokenBucket(1.0, time);
        bucket.acquire();
        time.advance(10_000);
        bucket.acquire();
        assertEquals(0, time.slept);
        bucket.acquire();
        assertEquals(1000, time.slept);
    }
}

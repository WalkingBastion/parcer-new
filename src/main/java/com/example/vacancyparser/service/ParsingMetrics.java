package com.example.vacancyparser.service;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import org.springframework.stereotype.Component;

@Component
public class ParsingMetrics {

    private final Counter parseSuccess;
    private final Counter parseFailure;
    private final Counter savedInserted;
    private final Counter savedUpdated;
    private final Timer successTimer;
    private final Timer failureTimer;
    private final Timer lockWaitTimer;

    public ParsingMetrics(MeterRegistry registry) {
        this.parseSuccess = Counter.builder("vacancy.parse.result")
                .description("Number of vacancy pages processed")
                .tag("result", "success")
                .register(registry);
        this.parseFailure = Counter.builder("vacancy.parse.result")
                .description("Number of vacancy pages processed")
                .tag("result", "failure")
                .register(registry);
        this.savedInserted = Counter.builder("vacancy.db.saved")
                .description("Vacancy rows committed to the database")
                .tag("operation", "insert")
                .register(registry);
        this.savedUpdated = Counter.builder("vacancy.db.saved")
                .description("Vacancy rows committed to the database")
                .tag("operation", "update")
                .register(registry);
        this.successTimer = durationTimer(registry, "success");
        this.failureTimer = durationTimer(registry, "failure");
        this.lockWaitTimer = Timer.builder("vacancy.store.lock.wait")
                .description("Time spent waiting for the vacancy write lock")
                .publishPercentileHistogram()
                .minimumExpectedValue(Duration.ofNanos(1_000))
                .maximumExpectedValue(Duration.ofSeconds(10))
                .register(registry);
    }

    private static Timer durationTimer(MeterRegistry registry, String result) {
        return Timer.builder("vacancy.parse.duration")
                .description("End-to-end processing time of one vacancy page")
                .tag("result", result)
                .publishPercentileHistogram()
                .minimumExpectedValue(Duration.ofMillis(1))
                .maximumExpectedValue(Duration.ofSeconds(30))
                .register(registry);
    }

    public void success(long nanos) {
        parseSuccess.increment();
        successTimer.record(nanos, TimeUnit.NANOSECONDS);
    }

    public void failure(long nanos) {
        parseFailure.increment();
        failureTimer.record(nanos, TimeUnit.NANOSECONDS);
    }

    public void saved(boolean created) {
        if (created) {
            savedInserted.increment();
        } else {
            savedUpdated.increment();
        }
    }

    public void lockWait(long nanos) {
        lockWaitTimer.record(nanos, TimeUnit.NANOSECONDS);
    }
}

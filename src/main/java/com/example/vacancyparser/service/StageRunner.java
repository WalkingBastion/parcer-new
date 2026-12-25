package com.example.vacancyparser.service;

import java.util.function.Supplier;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class StageRunner {

    private static final Logger log = LoggerFactory.getLogger(StageRunner.class);

    private final ObservationRegistry registry;

    public StageRunner(ObservationRegistry registry) {
        this.registry = registry;
    }

    public <T> T run(String stage, Supplier<T> action) {
        Observation observation = Observation
                .createNotStarted("vacancy.stage." + stage, registry)
                .contextualName("vacancy " + stage);
        return observation.observe(() -> {
            long started = System.nanoTime();
            try {
                return action.get();
            } finally {
                log.info("stage={} durationMs={}", stage, (System.nanoTime() - started) / 1_000_000.0);
            }
        });
    }
}

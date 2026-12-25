package com.example.vacancyparser.config;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.jvm.ExecutorServiceMetrics;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ConcurrencyConfig {

    @Bean(name = "parserExecutor", destroyMethod = "shutdown")
    public ExecutorService parserExecutor(AppProperties properties, MeterRegistry registry) {
        AtomicInteger sequence = new AtomicInteger();
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "parser-worker-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        AppProperties.Pool pool = properties.pool();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                pool.core(),
                pool.max(),
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(pool.queue()),
                factory,
                new ThreadPoolExecutor.CallerRunsPolicy());
        new ExecutorServiceMetrics(executor, "parser", List.of()).bindTo(registry);
        return executor;
    }

    @Bean(name = "queryPool", destroyMethod = "shutdown")
    public ForkJoinPool queryPool(AppProperties properties, MeterRegistry registry) {
        ForkJoinPool pool = new ForkJoinPool(properties.pool().queryParallelism());
        new ExecutorServiceMetrics(pool, "query", List.of()).bindTo(registry);
        return pool;
    }
}

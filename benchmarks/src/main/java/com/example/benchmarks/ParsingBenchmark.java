package com.example.benchmarks;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class ParsingBenchmark {

    @Param({"200", "1000"})
    public int pages;

    @Param({"4"})
    public int threads;

    private List<String> html;
    private ExecutorService executor;
    private ForkJoinPool pool;

    @Setup(Level.Trial)
    public void setup() {
        html = new ArrayList<>(pages);
        for (int i = 0; i < pages; i++) {
            html.add(PageGenerator.page(i));
        }
        executor = Executors.newFixedThreadPool(threads);
        pool = new ForkJoinPool(threads);
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        executor.shutdownNow();
        pool.shutdownNow();
    }

    @Benchmark
    public List<ParsedPage> forLoop() {
        List<ParsedPage> result = new ArrayList<>(html.size());
        for (int i = 0; i < html.size(); i++) {
            result.add(PageParser.parse(html.get(i)));
        }
        return result;
    }

    @Benchmark
    public List<ParsedPage> sequentialStream() {
        return html.stream().map(PageParser::parse).collect(Collectors.toList());
    }

    @Benchmark
    public List<ParsedPage> parallelStreamCommonPool() {
        return html.parallelStream().map(PageParser::parse).collect(Collectors.toList());
    }

    @Benchmark
    public List<ParsedPage> parallelStreamCustomPool() throws Exception {
        return pool.submit(() -> html.parallelStream().map(PageParser::parse).collect(Collectors.toList())).get();
    }

    @Benchmark
    public List<ParsedPage> fixedThreadPoolFutures() throws Exception {
        List<Future<ParsedPage>> futures = new ArrayList<>(html.size());
        for (String page : html) {
            futures.add(executor.submit(() -> PageParser.parse(page)));
        }
        List<ParsedPage> result = new ArrayList<>(futures.size());
        for (Future<ParsedPage> future : futures) {
            result.add(future.get());
        }
        return result;
    }
}

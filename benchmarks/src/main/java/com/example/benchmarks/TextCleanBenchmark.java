package com.example.benchmarks;

import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class TextCleanBenchmark {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private final String input = "  Senior   Java\u00a0Developer \n\t with   Spring   Boot  and    Kafka  experience   ".repeat(20);

    @Benchmark
    public String regexReplaceAll() {
        return input.replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
    }

    @Benchmark
    public String precompiledPattern() {
        return WHITESPACE.matcher(input.replace('\u00a0', ' ')).replaceAll(" ").trim();
    }

    @Benchmark
    public String manualLoop() {
        StringBuilder builder = new StringBuilder(input.length());
        boolean pendingSpace = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (Character.isWhitespace(c) || c == '\u00a0') {
                pendingSpace = builder.length() > 0;
            } else {
                if (pendingSpace) {
                    builder.append(' ');
                    pendingSpace = false;
                }
                builder.append(c);
            }
        }
        return builder.toString();
    }
}

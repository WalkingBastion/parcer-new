package com.example.vacancyparser.service;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

import com.example.vacancyparser.config.AppProperties;
import com.example.vacancyparser.dto.CollectResult;
import com.example.vacancyparser.dto.VacancyDto;
import com.example.vacancyparser.model.ParsedVacancy;
import com.example.vacancyparser.parser.VacancyExtractor;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

@Service
public class VacancyService {

    private static final Logger log = LoggerFactory.getLogger(VacancyService.class);

    private final PageFetcher fetcher;
    private final VacancyExtractor extractor;
    private final VacancyStore store;
    private final StatsRegistry stats;
    private final ExecutorService executor;
    private final ObservationRegistry observationRegistry;
    private final StageRunner stages;
    private final ParsingMetrics metrics;
    private final int maxUrls;

    public VacancyService(PageFetcher fetcher,
                          VacancyExtractor extractor,
                          VacancyStore store,
                          StatsRegistry stats,
                          @Qualifier("parserExecutor") ExecutorService executor,
                          ObservationRegistry observationRegistry,
                          StageRunner stages,
                          ParsingMetrics metrics,
                          AppProperties properties) {
        this.fetcher = fetcher;
        this.extractor = extractor;
        this.store = store;
        this.stats = stats;
        this.executor = executor;
        this.observationRegistry = observationRegistry;
        this.stages = stages;
        this.metrics = metrics;
        this.maxUrls = properties.fetch().maxUrlsPerRequest();
    }

    public List<CollectResult> collect(Collection<String> urls) {
        return collectAsync(urls).join();
    }

    public CompletableFuture<List<CollectResult>> collectAsync(Collection<String> rawUrls) {
        if (rawUrls == null || rawUrls.isEmpty()) {
            throw new IllegalArgumentException("Provide 'url' or a non-empty 'urls' array");
        }
        if (rawUrls.size() > maxUrls) {
            throw new IllegalArgumentException("Too many URLs: " + rawUrls.size() + " (max " + maxUrls + ")");
        }
        Observation parent = observationRegistry.getCurrentObservation();
        Set<String> seen = new LinkedHashSet<>();
        List<CompletableFuture<CollectResult>> futures = new ArrayList<>();
        for (String raw : rawUrls) {
            String url;
            try {
                url = normalize(raw);
            } catch (IllegalArgumentException e) {
                futures.add(CompletableFuture.completedFuture(
                        CollectResult.failure(raw, e.getMessage(), Thread.currentThread().getName())));
                continue;
            }
            if (seen.add(url)) {
                futures.add(submit(url, parent));
            }
        }
        return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .thenApply(ignored -> futures.stream().map(CompletableFuture::join).toList());
    }

    public VacancyDto processTracked(String url, Observation parent) {
        long started = System.nanoTime();
        Observation observation = Observation.createNotStarted("vacancy.process", observationRegistry)
                .parentObservation(parent)
                .highCardinalityKeyValue("url", url);
        try {
            VacancyDto result = observation.observe(() -> {
                return process(url);
            });
            metrics.success(System.nanoTime() - started);
            return result;
        } catch (RuntimeException e) {
            metrics.failure(System.nanoTime() - started);
            throw e;
        }
    }

    private VacancyDto process(String url) {
        String html = stages.run("fetch", () -> fetcher.fetch(url));
        ParsedVacancy parsed = stages.run("parse", () -> extractor.extract(html, url));
        return stages.run("store", () -> store.upsert(url, parsed));
    }

    private CompletableFuture<CollectResult> submit(String url, Observation parent) {
        return CompletableFuture.supplyAsync(() -> run(url, parent), executor);
    }

    private CollectResult run(String url, Observation parent) {
        String thread = Thread.currentThread().getName();
        try {
            VacancyDto vacancy = processTracked(url, parent);
            stats.success(thread);
            return CollectResult.ok(url, vacancy, thread);
        } catch (Exception e) {
            stats.failure(thread);
            log.warn("Failed to process {}: {}", url, e.toString());
            return CollectResult.failure(url, e.getClass().getSimpleName() + ": " + e.getMessage(), thread);
        }
    }

    private static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("URL must not be blank");
        }
        URI uri = URI.create(raw.trim());
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("Only http/https URLs are supported: " + raw);
        }
        if (uri.getHost() == null) {
            throw new IllegalArgumentException("URL has no host: " + raw);
        }
        return uri.toString();
    }
}

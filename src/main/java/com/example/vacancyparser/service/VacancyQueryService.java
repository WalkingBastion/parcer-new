package com.example.vacancyparser.service;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import com.example.vacancyparser.config.AppProperties;
import com.example.vacancyparser.dto.PageResult;
import com.example.vacancyparser.dto.VacancyDto;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

@Service
public class VacancyQueryService {

    private static final String ALLOWED_SORT =
            "id, title, company, city, salary, postedDate, createdAt, updatedAt";
    private static final Set<String> SEARCH_SORT =
            Set.of("id", "title", "city", "salary", "postedDate", "createdAt", "updatedAt");

    private final VacancyReader reader;
    private final ForkJoinPool queryPool;
    private final boolean fetchJoin;
    private final Timer answerTimer;
    private final Timer searchTimer;

    public VacancyQueryService(VacancyReader reader, ForkJoinPool queryPool, AppProperties properties,
                               MeterRegistry registry) {
        this.reader = reader;
        this.queryPool = queryPool;
        this.fetchJoin = properties.perf().fetchJoin();
        this.answerTimer = queryTimer(registry, "answer");
        this.searchTimer = queryTimer(registry, "search");
    }

    private static Timer queryTimer(MeterRegistry registry, String endpoint) {
        return Timer.builder("vacancy.query.duration")
                .tag("endpoint", endpoint)
                .publishPercentileHistogram()
                .minimumExpectedValue(Duration.ofMillis(1))
                .maximumExpectedValue(Duration.ofSeconds(30))
                .register(registry);
    }

    private record Computed(List<VacancyDto> sorted, Map<String, Long> cityCounts) {
    }

    public PageResult<VacancyDto> query(int page, int size, String sortBy, String direction,
                                        String city, String company, String text) {
        validatePaging(page, size);
        boolean descending = isDescending(direction);
        Comparator<VacancyDto> comparator = comparator(sortBy, descending).thenComparing(VacancyDto::id);
        Predicate<VacancyDto> filter = vacancy ->
                contains(vacancy.city(), city)
                        && contains(vacancy.company(), company)
                        && (text == null || text.isBlank()
                        || contains(vacancy.title(), text)
                        || contains(vacancy.requirements(), text));

        long started = System.nanoTime();
        List<VacancyDto> all = reader.loadAll(fetchJoin);
        Computed computed;
        try {
            computed = queryPool.submit(() -> {
                List<VacancyDto> sorted = all.parallelStream()
                        .filter(filter)
                        .sorted(comparator)
                        .collect(Collectors.toList());
                Map<String, Long> counts = sorted.parallelStream()
                        .collect(Collectors.groupingByConcurrent(
                                vacancy -> vacancy.city() == null ? "unknown" : vacancy.city(),
                                Collectors.counting()));
                return new Computed(sorted, new TreeMap<>(counts));
            }).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Query interrupted", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Query failed", e.getCause());
        }

        int total = computed.sorted().size();
        int from = (int) Math.min((long) page * size, total);
        int to = Math.min(from + size, total);
        List<VacancyDto> content = computed.sorted().subList(from, to);
        int totalPages = (int) Math.ceil(total / (double) size);
        answerTimer.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        return new PageResult<>(content, page, size, total, totalPages, sortBy, descending ? "desc" : "asc",
                computed.cityCounts());
    }

    public PageResult<VacancyDto> search(int page, int size, String sortBy, String direction, String city) {
        validatePaging(page, size);
        if (!SEARCH_SORT.contains(sortBy)) {
            throw new IllegalArgumentException("Unsupported sortBy '" + sortBy + "'. Allowed: " + SEARCH_SORT);
        }
        Sort.Direction sortDirection = isDescending(direction) ? Sort.Direction.DESC : Sort.Direction.ASC;
        long started = System.nanoTime();
        Page<VacancyDto> result = reader.search(city, PageRequest.of(page, size, Sort.by(sortDirection, sortBy)));
        searchTimer.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        return new PageResult<>(result.getContent(), page, size, result.getTotalElements(), result.getTotalPages(),
                sortBy, sortDirection.name().toLowerCase(Locale.ROOT), Map.of());
    }

    private static void validatePaging(int page, int size) {
        if (page < 0) {
            throw new IllegalArgumentException("page must be >= 0");
        }
        if (size < 1 || size > 100) {
            throw new IllegalArgumentException("size must be between 1 and 100");
        }
    }

    private static boolean isDescending(String direction) {
        if ("asc".equalsIgnoreCase(direction)) {
            return false;
        }
        if ("desc".equalsIgnoreCase(direction)) {
            return true;
        }
        throw new IllegalArgumentException("direction must be 'asc' or 'desc'");
    }

    private static Comparator<VacancyDto> comparator(String sortBy, boolean descending) {
        return switch (sortBy) {
            case "id" -> directed(Comparator.comparing(VacancyDto::id), descending);
            case "title" -> byText(VacancyDto::title, descending);
            case "company" -> byText(VacancyDto::company, descending);
            case "city" -> byText(VacancyDto::city, descending);
            case "salary" -> byText(VacancyDto::salary, descending);
            case "postedDate" -> byText(VacancyDto::postedDate, descending);
            case "createdAt" -> directed(Comparator.comparing(VacancyDto::createdAt), descending);
            case "updatedAt" -> directed(Comparator.comparing(VacancyDto::updatedAt), descending);
            default -> throw new IllegalArgumentException(
                    "Unsupported sortBy '" + sortBy + "'. Allowed: " + ALLOWED_SORT);
        };
    }

    private static Comparator<VacancyDto> directed(Comparator<VacancyDto> comparator, boolean descending) {
        return descending ? comparator.reversed() : comparator;
    }

    private static Comparator<VacancyDto> byText(Function<VacancyDto, String> extractor, boolean descending) {
        Comparator<String> base = String.CASE_INSENSITIVE_ORDER;
        if (descending) {
            base = base.reversed();
        }
        return Comparator.comparing(extractor, Comparator.nullsLast(base));
    }

    private static boolean contains(String value, String needle) {
        if (needle == null || needle.isBlank()) {
            return true;
        }
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
    }
}

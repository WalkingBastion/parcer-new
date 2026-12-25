package com.example.vacancyparser.service;

import java.util.concurrent.locks.ReentrantLock;

import com.example.vacancyparser.config.AppProperties;
import com.example.vacancyparser.dto.VacancyDto;
import com.example.vacancyparser.model.ParsedVacancy;
import com.example.vacancyparser.parser.Texts;

import org.springframework.stereotype.Service;

@Service
public class VacancyStore {

    private static final int STRIPES = 64;

    private final VacancyWriter writer;
    private final CompanyRegistry companies;
    private final ParsingMetrics metrics;
    private final ReentrantLock[] locks;

    public VacancyStore(VacancyWriter writer, CompanyRegistry companies, ParsingMetrics metrics,
                        AppProperties properties) {
        this.writer = writer;
        this.companies = companies;
        this.metrics = metrics;
        int size = properties.perf().globalLock() ? 1 : STRIPES;
        this.locks = new ReentrantLock[size];
        for (int i = 0; i < size; i++) {
            locks[i] = new ReentrantLock();
        }
    }

    public VacancyDto upsert(String url, ParsedVacancy parsed) {
        String companyName = Texts.truncate(parsed.company(), 300);
        Long companyId = companyName == null ? null : companies.idFor(companyName);
        ReentrantLock lock = locks[Math.floorMod(url.hashCode(), locks.length)];
        long waitStarted = System.nanoTime();
        lock.lock();
        metrics.lockWait(System.nanoTime() - waitStarted);
        try {
            return writer.write(url, parsed, companyId, companyName);
        } finally {
            lock.unlock();
        }
    }
}

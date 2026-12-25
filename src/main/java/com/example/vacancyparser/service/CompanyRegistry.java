package com.example.vacancyparser.service;

import java.util.concurrent.ConcurrentHashMap;

import com.example.vacancyparser.model.Company;
import com.example.vacancyparser.repository.CompanyRepository;

import org.springframework.stereotype.Component;

@Component
public class CompanyRegistry {

    private final CompanyRepository repository;
    private final ConcurrentHashMap<String, Long> ids = new ConcurrentHashMap<>();

    public CompanyRegistry(CompanyRepository repository) {
        this.repository = repository;
    }

    public Long idFor(String name) {
        return ids.computeIfAbsent(name, key -> repository.findByName(key)
                .orElseGet(() -> repository.save(new Company(key)))
                .getId());
    }
}

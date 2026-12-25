package com.example.vacancyparser.service;

import java.time.Instant;

import com.example.vacancyparser.dto.VacancyDto;
import com.example.vacancyparser.model.Company;
import com.example.vacancyparser.model.ParsedVacancy;
import com.example.vacancyparser.model.Vacancy;
import com.example.vacancyparser.parser.Texts;
import com.example.vacancyparser.repository.CompanyRepository;
import com.example.vacancyparser.repository.VacancyRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class VacancyWriter {

    private final VacancyRepository vacancies;
    private final CompanyRepository companies;
    private final ParsingMetrics metrics;

    public VacancyWriter(VacancyRepository vacancies, CompanyRepository companies, ParsingMetrics metrics) {
        this.vacancies = vacancies;
        this.companies = companies;
        this.metrics = metrics;
    }

    @Transactional
    public VacancyDto write(String url, ParsedVacancy parsed, Long companyId, String companyName) {
        Vacancy existing = vacancies.findByUrl(url).orElse(null);
        final boolean created = existing == null;
        Vacancy vacancy = created ? new Vacancy() : existing;
        Company company = companyId == null ? null : companies.getReferenceById(companyId);
        vacancy.setUrl(url);
        vacancy.setTitle(Texts.truncate(parsed.title(), 500));
        vacancy.setCompany(company);
        vacancy.setSalary(Texts.truncate(parsed.salary(), 300));
        vacancy.setRequirements(Texts.truncate(parsed.requirements(), 4000));
        vacancy.setCity(Texts.truncate(parsed.city(), 200));
        vacancy.setPostedDate(Texts.truncate(parsed.postedDate(), 64));
        Instant now = Instant.now();
        if (vacancy.getCreatedAt() == null) {
            vacancy.setCreatedAt(now);
        }
        vacancy.setUpdatedAt(now);
        Vacancy saved = vacancies.save(vacancy);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                metrics.saved(created);
            }
        });
        return VacancyDto.from(saved, companyName);
    }
}

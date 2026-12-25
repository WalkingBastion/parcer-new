package com.example.vacancyparser.service;

import java.util.List;

import com.example.vacancyparser.dto.VacancyDto;
import com.example.vacancyparser.model.Vacancy;
import com.example.vacancyparser.repository.VacancyRepository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VacancyReader {

    private final VacancyRepository repository;

    public VacancyReader(VacancyRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public List<VacancyDto> loadAll(boolean fetchJoin) {
        List<Vacancy> vacancies = fetchJoin ? repository.findAllWithCompany() : repository.findAll();
        return vacancies.stream().map(VacancyReader::toDto).toList();
    }

    @Transactional(readOnly = true)
    public Page<VacancyDto> search(String city, Pageable pageable) {
        Page<Vacancy> page = city == null || city.isBlank()
                ? repository.findAllBy(pageable)
                : repository.findByCity(city.trim(), pageable);
        return page.map(VacancyReader::toDto);
    }

    private static VacancyDto toDto(Vacancy vacancy) {
        String company = vacancy.getCompany() == null ? null : vacancy.getCompany().getName();
        return VacancyDto.from(vacancy, company);
    }
}

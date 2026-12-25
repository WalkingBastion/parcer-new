package com.example.vacancyparser.repository;

import java.util.List;
import java.util.Optional;

import com.example.vacancyparser.model.Vacancy;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface VacancyRepository extends JpaRepository<Vacancy, Long> {

    Optional<Vacancy> findByUrl(String url);

    @Query("select v.url from Vacancy v")
    List<String> findAllUrls();

    @Query("select v from Vacancy v left join fetch v.company")
    List<Vacancy> findAllWithCompany();

    @EntityGraph(attributePaths = "company")
    Page<Vacancy> findByCity(String city, Pageable pageable);

    @EntityGraph(attributePaths = "company")
    Page<Vacancy> findAllBy(Pageable pageable);
}

package com.example.vacancyparser.repository;

import java.util.Optional;

import com.example.vacancyparser.model.Company;

import org.springframework.data.jpa.repository.JpaRepository;

public interface CompanyRepository extends JpaRepository<Company, Long> {

    Optional<Company> findByName(String name);
}

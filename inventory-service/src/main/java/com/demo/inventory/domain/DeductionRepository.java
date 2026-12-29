package com.demo.inventory.domain;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DeductionRepository extends JpaRepository<DeductionRecord, Long> {

    Optional<DeductionRecord> findByDeductionId(String deductionId);
}

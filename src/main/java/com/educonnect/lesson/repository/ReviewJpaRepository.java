package com.educonnect.lesson.repository;

import com.educonnect.lesson.domain.Review;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.context.annotation.Profile;

import java.util.Optional;

/** Repository JPA chuẩn; giữ riêng đường ghi JDBC auth. */
@Profile("db-dev")
public interface ReviewJpaRepository extends JpaRepository<Review, Long> {
    Optional<Review> findByContractId(Long contractId);

    boolean existsByContractId(Long contractId);
}

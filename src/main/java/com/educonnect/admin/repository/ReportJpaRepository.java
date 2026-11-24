package com.educonnect.admin.repository;

import com.educonnect.admin.domain.Report;
import jakarta.persistence.LockModeType;
import org.springframework.context.annotation.Profile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/** Repository JPA cho reports; dùng chung với khóa bi quan khi xử lý trạng thái. */
@Profile("db-dev")
public interface ReportJpaRepository extends JpaRepository<Report, Long> {
    Optional<Report> findByPublicCode(String publicCode);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Report r where r.id = :id")
    Optional<Report> findLockedById(@Param("id") Long id);
}

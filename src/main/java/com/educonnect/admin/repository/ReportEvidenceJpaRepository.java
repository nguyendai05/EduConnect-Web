package com.educonnect.admin.repository;

import com.educonnect.admin.domain.ReportEvidence;
import com.educonnect.admin.domain.ReportEvidenceId;
import org.springframework.context.annotation.Profile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** Repository JPA cho report_evidence. */
@Profile("db-dev")
public interface ReportEvidenceJpaRepository extends JpaRepository<ReportEvidence, ReportEvidenceId> {
    List<ReportEvidence> findByIdReportIdOrderByIdFileIdAsc(Long reportId);

    long countByIdReportId(Long reportId);
}

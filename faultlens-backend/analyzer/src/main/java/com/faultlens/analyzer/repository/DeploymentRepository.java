package com.faultlens.analyzer.repository;

import com.faultlens.analyzer.model.Deployment;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Every access names its project; see {@link AnalysisRepository} for why this is no JpaRepository. */
public interface DeploymentRepository extends Repository<Deployment, Long> {
    /** Stores a new deployment in the project set on it. */
    Deployment save(Deployment deployment);

    Optional<Deployment> findFirstByProjectIdAndDeployedAtBeforeOrderByDeployedAtDesc(Long projectId, Instant before);

    /**
     * Deployment history page of a project, newest first, filtered in the database (not on one page
     * in the browser). Both filters are always bound to non-null values, so PostgreSQL never has to
     * guess the type of a null parameter: {@code servicePattern} is a lower-case LIKE pattern
     * with {@code !} as escape ("%" = any service), {@code environment} "" means any.
     */
    @Query(value = """
            select d from Deployment d
            where d.projectId = :projectId
              and lower(d.serviceName) like :servicePattern escape '!'
              and (:environment = '' or d.environment = :environment)
            order by d.deployedAt desc, d.id desc""",
            countQuery = """
            select count(d) from Deployment d
            where d.projectId = :projectId
              and lower(d.serviceName) like :servicePattern escape '!'
              and (:environment = '' or d.environment = :environment)""")
    Page<Deployment> search(@Param("projectId") Long projectId,
                            @Param("servicePattern") String servicePattern,
                            @Param("environment") String environment,
                            Pageable pageable);
}

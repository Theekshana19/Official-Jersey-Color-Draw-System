package com.rcc.jerseydraw.audit;

import org.springframework.data.repository.Repository;

import java.util.List;

/**
 * Append-only by construction.
 *
 * Extends {@link Repository} rather than {@code JpaRepository} so that {@code delete},
 * {@code deleteById} and {@code deleteAll} are never handed to the application. A record that can be
 * removed is not a record, and the database trigger that would reject the attempt should not be the
 * only thing standing in the way.
 */
public interface AuditEventRepository extends Repository<AuditEventEntity, Long> {

    AuditEventEntity save(AuditEventEntity event);

    List<AuditEventEntity> findByDrawIdOrderByIdAsc(Long drawId);

    long count();
}

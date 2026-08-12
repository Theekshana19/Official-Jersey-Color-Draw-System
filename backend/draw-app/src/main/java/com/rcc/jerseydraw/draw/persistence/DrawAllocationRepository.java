package com.rcc.jerseydraw.draw.persistence;

import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Deliberately extends {@link Repository} rather than {@code JpaRepository}.
 *
 * {@code JpaRepository} would hand the application {@code delete}, {@code deleteById},
 * {@code deleteAll} and {@code flush}-based update paths for free. There is no legitimate use for any
 * of them on an official allocation, so they are simply not declared — the capability does not exist
 * to be called by mistake, by a future refactor, or by a controller written in a hurry.
 *
 * Combined with an entity that has no mutators and a database trigger that rejects UPDATE and DELETE,
 * an allocation is insert-once at three independent levels.
 */
public interface DrawAllocationRepository extends Repository<DrawAllocationEntity, Long> {

    DrawAllocationEntity save(DrawAllocationEntity allocation);

    List<DrawAllocationEntity> saveAll(Iterable<DrawAllocationEntity> allocations);

    List<DrawAllocationEntity> findByDrawId(Long drawId);

    Optional<DrawAllocationEntity> findByDrawIdAndBatchId(Long drawId, Long batchId);

    long countByDrawId(Long drawId);
}

package com.rcc.jerseydraw.draw.persistence;

import com.rcc.draw.draw.domain.DrawStatus;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface DrawRepository extends JpaRepository<DrawEntity, Long> {

    Optional<DrawEntity> findByDrawCode(String drawCode);

    List<DrawEntity> findByEventIdOrderByIdDesc(Long eventId);

    /**
     * @deprecated After Start New there are multiple draws per category. Prefer
     * {@link #findOpenByEventIdAndCategory} or {@link #findByEventIdAndCeremonySeriesAndCategory}.
     */
    @Deprecated
    Optional<DrawEntity> findByEventIdAndCategory(Long eventId, DrawCategory category);

    /** Open (non-terminal) round for a category — the one Start New / lock-order care about. */
    @Query("""
            select d from DrawEntity d
            where d.eventId = :eventId and d.category = :category
              and d.status not in (com.rcc.draw.draw.domain.DrawStatus.COMPLETED,
                                   com.rcc.draw.draw.domain.DrawStatus.CANCELLED)
            """)
    Optional<DrawEntity> findOpenByEventIdAndCategory(@Param("eventId") Long eventId,
                                                      @Param("category") DrawCategory category);

    @Query("""
            select coalesce(max(d.ceremonySeries), 0) from DrawEntity d
            where d.eventId = :eventId and d.category is not null
            """)
    Integer maxCeremonySeries(@Param("eventId") Long eventId);

    List<DrawEntity> findByEventIdAndCeremonySeriesAndCategoryIsNotNullOrderByRoundOrderAsc(
            Long eventId, Integer ceremonySeries);

    Optional<DrawEntity> findByEventIdAndCeremonySeriesAndCategory(
            Long eventId, Integer ceremonySeries, DrawCategory category);

    /** Both rounds in ceremony order: Senior, then Junior. */
    List<DrawEntity> findByEventIdAndCategoryIsNotNullOrderByRoundOrderAsc(Long eventId);

    boolean existsByEventIdAndStatusIn(Long eventId, List<DrawStatus> statuses);

    /**
     * Reads the draw row under a pessimistic write lock, which on SQL Server becomes
     * {@code WITH (UPDLOCK, ROWLOCK, HOLDLOCK)}.
     *
     * This is the mechanism that makes concurrent locking safe. Two simultaneous lock requests both
     * try to acquire this row; the second blocks until the first commits, then re-reads a draw whose
     * status is already LOCKED and returns the existing result instead of allocating again. Without
     * it, both transactions could read DRAFT, both pass validation, and both attempt to insert a full
     * set of allocations — at which point the unique indexes would reject one of them, but only after
     * the second had already generated a second, different shuffle.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from DrawEntity d where d.id = :id")
    Optional<DrawEntity> findByIdForUpdate(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from DrawEntity d where d.drawCode = :drawCode")
    Optional<DrawEntity> findByDrawCodeForUpdate(@Param("drawCode") String drawCode);
}

package com.rcc.jerseydraw.batch;

import com.rcc.draw.draw.domain.ParticipationStatus;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BatchRepository extends JpaRepository<BatchEntity, Long> {

    List<BatchEntity> findByEventIdAndActiveTrueOrderByBatchYearAsc(Long eventId);

    /** Admin roster including soft-deactivated batches. */
    List<BatchEntity> findByEventIdOrderByBatchYearAsc(Long eventId);

    List<BatchEntity> findByEventIdAndActiveTrueAndEligibilityStatusOrderByBatchYearAsc(
            Long eventId, ParticipationStatus eligibilityStatus);

    Optional<BatchEntity> findByEventIdAndBatchYear(Long eventId, int batchYear);

    /** The batches of one category round. Category membership lives on the batch, not on a participant row. */
    List<BatchEntity> findByEventIdAndActiveTrueAndDrawCategoryOrderByBatchYearAsc(
            Long eventId, DrawCategory drawCategory);
}

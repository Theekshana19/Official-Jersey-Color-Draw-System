package com.rcc.jerseydraw.colour;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface JerseyColourRepository extends JpaRepository<JerseyColourEntity, Long> {

    List<JerseyColourEntity> findByEventIdOrderByDisplayOrderAscSlotNumberAsc(Long eventId);

    List<JerseyColourEntity> findByEventIdAndActiveTrueOrderByDisplayOrderAscSlotNumberAsc(Long eventId);
}

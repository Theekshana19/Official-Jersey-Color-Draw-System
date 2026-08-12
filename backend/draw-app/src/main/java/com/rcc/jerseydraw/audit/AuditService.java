package com.rcc.jerseydraw.audit;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Writes audit records. There is no update or delete path, here or in the database. */
@Service
public class AuditService {

    public static final String DRAW_CREATED = "DRAW_CREATED";
    public static final String DRAW_MARKED_READY = "DRAW_MARKED_READY";
    public static final String DRAW_RETURNED_TO_DRAFT = "DRAW_RETURNED_TO_DRAFT";
    public static final String DRAW_LOCKED = "DRAW_LOCKED";
    public static final String ALLOCATIONS_GENERATED = "ALLOCATIONS_GENERATED";
    public static final String COMMITMENT_PUBLISHED = "COMMITMENT_PUBLISHED";
    public static final String CEREMONY_OPENED = "CEREMONY_OPENED";
    public static final String ATTENDANCE_CHANGED = "ATTENDANCE_CHANGED";
    public static final String ELIGIBILITY_CHANGED = "ELIGIBILITY_CHANGED";
    public static final String TEAM_TOKEN_ISSUED = "TEAM_TOKEN_ISSUED";
    public static final String RESULT_RELEASED = "RESULT_RELEASED";
    public static final String RESULT_REPLAYED = "RESULT_REPLAYED";
    public static final String RESULT_PUBLISHED = "RESULT_PUBLISHED";
    public static final String DRAW_COMPLETED = "DRAW_COMPLETED";
    public static final String DRAW_CANCELLED = "DRAW_CANCELLED";
    public static final String VERIFICATION_RUN = "VERIFICATION_RUN";

    public static final String ACTOR_ADMIN = "ADMIN";
    public static final String ACTOR_TEAM = "TEAM";
    public static final String ACTOR_SYSTEM = "SYSTEM";

    private final AuditEventRepository repository;

    public AuditService(AuditEventRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void record(Long drawId, String eventType, String actorType, String actorId,
                       String entityType, Long entityId, Map<String, Object> payload) {
        repository.save(new AuditEventEntity(
                drawId, eventType, actorType, actorId, entityType, entityId, toJson(payload)));
    }

    public void recordAdmin(Long drawId, String eventType, String actorId, Map<String, Object> payload) {
        record(drawId, eventType, ACTOR_ADMIN, actorId, "DRAW", drawId, payload);
    }

    public void recordTeam(Long drawId, String eventType, Long batchId, Map<String, Object> payload) {
        record(drawId, eventType, ACTOR_TEAM, "batch:" + batchId, "BATCH", batchId, payload);
    }

    @Transactional(readOnly = true)
    public List<AuditEventEntity> forDraw(Long drawId) {
        return repository.findByDrawIdOrderByIdAsc(drawId);
    }

    /**
     * Minimal JSON writer. Deliberately not Jackson: this runs inside the lock transaction, and a
     * serialiser that could be reconfigured elsewhere in the application is a way for a field to
     * start appearing in the audit log that should not be there.
     */
    private static String toJson(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            return null;
        }
        return payload.entrySet().stream()
                .map(entry -> "\"" + escape(entry.getKey()) + "\":" + renderValue(entry.getValue()))
                .collect(Collectors.joining(",", "{", "}"));
    }

    private static String renderValue(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value.toString();
        }
        return "\"" + escape(value.toString()) + "\"";
    }

    private static String escape(String raw) {
        return raw.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }
}

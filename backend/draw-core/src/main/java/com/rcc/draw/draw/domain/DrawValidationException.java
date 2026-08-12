package com.rcc.draw.draw.domain;

/**
 * A pre-lock validation rule failed. Carries the stable rule id from docs/00-domain-model.md §6
 * so the API layer can map it to a machine-readable error code and the admin UI can highlight
 * the specific failing row.
 */
public class DrawValidationException extends RuntimeException {

    private final String ruleId;

    public DrawValidationException(String ruleId, String message) {
        super(message);
        this.ruleId = ruleId;
    }

    /** e.g. {@code "V-2"}. */
    public String ruleId() {
        return ruleId;
    }

    @Override
    public String toString() {
        return "DrawValidationException[" + ruleId + "] " + getMessage();
    }
}

package com.example.hr_management_backend.features.leaves.model;

/**
 * Canonical leave-type classification shared across policy rules, balance tracking,
 * attendance synchronization, and payroll LOP evaluation.
 */
public enum LeaveTypeCanonical {
    CASUAL,
    SICK,
    EARNED,
    WORK_FROM_HOME,
    UNPAID,
    RESTRICTED_HOLIDAY,
    SHORT_BREAK,
    EARLY_OUT,
    LATE_ARRIVAL,
    OTHER;

    public static LeaveTypeCanonical from(String rawType) {
        if (rawType == null || rawType.isBlank()) {
            return CASUAL;
        }
        String norm = rawType.trim().toUpperCase().replaceAll("[\\s\\-_]+", "_");
        if (norm.contains("SHORT_BREAK") || norm.contains("SHORT_LEAVE")) {
            return SHORT_BREAK;
        }
        if (norm.contains("EARLY_OUT") || norm.contains("EARLY_LEAVE")) {
            return EARLY_OUT;
        }
        if (norm.contains("LATE_ARRIVAL") || norm.contains("LATE_IN")) {
            return LATE_ARRIVAL;
        }
        if (norm.contains("RESTRICTED")) {
            return RESTRICTED_HOLIDAY;
        }
        if ("WFH".equals(norm) || "WORK_FROM_HOME".equals(norm) || "WORKFROMHOME".equals(norm)) {
            return WORK_FROM_HOME;
        }
        if ("LOP".equals(norm) || "LOP_LEAVE".equals(norm) || "LOSS_OF_PAY".equals(norm)
                || "UNPAID".equals(norm) || "UNPAID_LEAVE".equals(norm)) {
            return UNPAID;
        }
        String base = norm.replaceAll("_LEAVE$", "");
        return switch (base) {
            case "SICK" -> SICK;
            case "EARNED" -> EARNED;
            case "CASUAL" -> CASUAL;
            default -> OTHER;
        };
    }

    public boolean isTimeBased() {
        return this == SHORT_BREAK || this == EARLY_OUT || this == LATE_ARRIVAL;
    }

    public boolean isUnpaid() {
        return this == UNPAID;
    }

    public boolean isWfh() {
        return this == WORK_FROM_HOME;
    }
}

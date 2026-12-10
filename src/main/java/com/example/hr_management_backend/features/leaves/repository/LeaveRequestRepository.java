package com.example.hr_management_backend.features.leaves.repository;

import com.example.hr_management_backend.features.leaves.model.LeaveRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;

@Repository
public interface LeaveRequestRepository extends JpaRepository<LeaveRequest, Long> {
    List<LeaveRequest> findByEmployeeIdOrderByCreatedAtDesc(Long employeeId);
    void deleteByEmployeeId(Long employeeId);

    List<LeaveRequest> findByStatusOrderByCreatedAtDesc(String status);

    @Query("SELECT lr FROM LeaveRequest lr WHERE (lr.status = 'PENDING' OR lr.status = 'CANCEL_REQUESTED') AND lr.employeeId IN " +
           "(SELECT e.id FROM Employee e WHERE e.manager.id = :managerId) ORDER BY lr.createdAt DESC")
    List<LeaveRequest> findPendingForManager(@Param("managerId") Long managerId);

    @Query("SELECT lr FROM LeaveRequest lr WHERE lr.status = 'PENDING' OR lr.status = 'CANCEL_REQUESTED' ORDER BY lr.createdAt DESC")
    List<LeaveRequest> findAllPendingOrCancelRequested();

    @Query("SELECT COUNT(lr) > 0 FROM LeaveRequest lr WHERE lr.employeeId = :employeeId " +
           "AND lr.status IN ('APPROVED', 'CANCEL_REQUESTED') AND :targetDate BETWEEN lr.startDate AND lr.endDate " +
           "AND (lr.isTimeBased IS NULL OR lr.isTimeBased = false)")
    boolean isEmployeeOnApprovedLeave(@Param("employeeId") Long employeeId, @Param("targetDate") LocalDate targetDate);

    @Query("SELECT DISTINCT lr.employeeId FROM LeaveRequest lr WHERE lr.employeeId IN :employeeIds " +
           "AND lr.status IN ('APPROVED', 'CANCEL_REQUESTED') AND :targetDate BETWEEN lr.startDate AND lr.endDate " +
           "AND (lr.isTimeBased IS NULL OR lr.isTimeBased = false)")
    List<Long> findEmployeeIdsOnApprovedLeave(@Param("employeeIds") List<Long> employeeIds, @Param("targetDate") LocalDate targetDate);

    @Query("SELECT COUNT(DISTINCT lr.employeeId) FROM LeaveRequest lr WHERE lr.status IN ('APPROVED', 'CANCEL_REQUESTED') " +
           "AND :targetDate BETWEEN lr.startDate AND lr.endDate " +
           "AND (lr.isTimeBased IS NULL OR lr.isTimeBased = false) " +
           "AND UPPER(COALESCE(lr.leaveType, '')) NOT IN ('WORK_FROM_HOME', 'WFH')")
    int countActiveLeavesOnDate(@Param("targetDate") LocalDate targetDate);

    /**
     * Overlap check that excludes time-based leave types (SHORT_BREAK, SHORT_LEAVE, EARLY_OUT, EARLY_LEAVE, LATE_ARRIVAL).
     * Uses indexed is_time_based column to prevent unindexed string wildcard scanning.
     */
    @Query("SELECT lr FROM LeaveRequest lr WHERE lr.employeeId = :employeeId " +
           "AND lr.status != 'REJECTED' AND lr.status != 'CANCELLED' AND lr.status != 'WITHDRAWN' " +
           "AND (lr.isTimeBased IS NULL OR lr.isTimeBased = false) " +
           "AND (:startDate <= lr.endDate AND :endDate >= lr.startDate)")
    List<LeaveRequest> findOverlappingLeaves(@Param("employeeId") Long employeeId,
                                            @Param("startDate") LocalDate startDate,
                                            @Param("endDate") LocalDate endDate);

    /**
     * Fetch all active leave/permission requests in a date range for session overlap policy rules.
     * Excludes REJECTED, CANCELLED, and WITHDRAWN statuses.
     */
    @Query("SELECT lr FROM LeaveRequest lr WHERE lr.employeeId = :employeeId " +
           "AND lr.status != 'REJECTED' AND lr.status != 'CANCELLED' AND lr.status != 'WITHDRAWN' " +
           "AND (:startDate <= lr.endDate AND :endDate >= lr.startDate)")
    List<LeaveRequest> findActiveLeavesInRange(@Param("employeeId") Long employeeId,
                                              @Param("startDate") LocalDate startDate,
                                              @Param("endDate") LocalDate endDate);

    @Query("SELECT lr FROM LeaveRequest lr WHERE lr.employeeId = :employeeId AND lr.status IN ('APPROVED', 'CANCEL_REQUESTED') AND lr.startDate <= :endDate AND lr.endDate >= :startDate")
    List<LeaveRequest> findApprovedLeavesForEmployeeInRange(@Param("employeeId") Long employeeId,
                                                           @Param("startDate") LocalDate startDate,
                                                           @Param("endDate") LocalDate endDate);

    @Query("SELECT lr FROM LeaveRequest lr WHERE lr.status IN ('APPROVED', 'CANCEL_REQUESTED') AND lr.startDate <= :endDate AND lr.endDate >= :startDate")
    List<LeaveRequest> findAllApprovedLeavesInRange(@Param("startDate") LocalDate startDate,
                                                   @Param("endDate") LocalDate endDate);

    /**
     * Count time-based (short break / early out / late arrival) requests for an employee within a date range cycle.
     * Uses indexed is_time_based column.
     */
    @Query("SELECT COUNT(lr) FROM LeaveRequest lr WHERE lr.employeeId = :employeeId " +
           "AND lr.status IN ('APPROVED', 'PENDING', 'CANCEL_REQUESTED') " +
           "AND lr.startDate >= :cycleStart AND lr.startDate <= :cycleEnd " +
           "AND UPPER(lr.leaveType) LIKE :typePattern")
    long countTimeBasedRequestsInCycle(@Param("employeeId") Long employeeId,
                                       @Param("cycleStart") LocalDate cycleStart,
                                       @Param("cycleEnd") LocalDate cycleEnd,
                                       @Param("typePattern") String typePattern);

    /**
     * Fetch time-based requests for an employee within a cycle to accurately aggregate actual time durations (in hours/minutes).
     * Used for HOURLY_SEPARATE and HOURLY_COMBINED policy modes.
     */
    @Query("SELECT lr FROM LeaveRequest lr WHERE lr.employeeId = :employeeId " +
           "AND lr.status IN ('APPROVED', 'PENDING', 'CANCEL_REQUESTED') " +
           "AND lr.startDate >= :cycleStart AND lr.startDate <= :cycleEnd " +
           "AND (lr.isTimeBased = true OR UPPER(lr.leaveType) LIKE '%SHORT%' OR UPPER(lr.leaveType) LIKE '%EARLY%' OR UPPER(lr.leaveType) LIKE '%LATE%') " +
           "AND (:typePattern IS NULL OR UPPER(lr.leaveType) LIKE :typePattern)")
    List<LeaveRequest> findTimeBasedRequestsInCycle(@Param("employeeId") Long employeeId,
                                                    @Param("cycleStart") LocalDate cycleStart,
                                                    @Param("cycleEnd") LocalDate cycleEnd,
                                                    @Param("typePattern") String typePattern);

    /**
     * Fetch leaves (approved + pending) scoped to a specific month range for calendar summary.
     * Avoids loading the employee's entire leave history.
     */
    @Query("SELECT lr FROM LeaveRequest lr WHERE lr.employeeId = :employeeId " +
           "AND lr.status IN ('APPROVED', 'PENDING', 'CANCEL_REQUESTED') " +
           "AND lr.startDate <= :endDate AND lr.endDate >= :startDate " +
           "ORDER BY lr.createdAt DESC")
    List<LeaveRequest> findActiveAndPendingInRange(@Param("employeeId") Long employeeId,
                                                   @Param("startDate") LocalDate startDate,
                                                   @Param("endDate") LocalDate endDate);

    /**
     * Batch fetch all approved leaves for a specific date across all employees.
     * Used by biometric import to avoid N+1 queries.
     */
    @Query("SELECT lr FROM LeaveRequest lr WHERE lr.status IN ('APPROVED', 'CANCEL_REQUESTED') " +
           "AND lr.startDate <= :targetDate AND lr.endDate >= :targetDate")
    List<LeaveRequest> findAllApprovedForDate(@Param("targetDate") LocalDate targetDate);

    /**
     * Sum total days of all PENDING leave requests for a given employee, type, and year.
     * Used for "Deduct on Submit" validation.
     */
    @Query("SELECT lr FROM LeaveRequest lr WHERE lr.status IN ('PENDING', 'CANCEL_REQUESTED') " +
           "AND (lr.approvedBy = :managerId OR lr.employeeId IN :employeeIds)")
    List<LeaveRequest> findOpenRequestsForManagerOrEmployees(@Param("managerId") Long managerId,
                                                             @Param("employeeIds") List<Long> employeeIds);

    @Query("SELECT lr FROM LeaveRequest lr WHERE lr.status IN ('PENDING', 'CANCEL_REQUESTED') AND lr.approvedBy = :managerId")
    List<LeaveRequest> findOpenRequestsByApprovedBy(@Param("managerId") Long managerId);

    @Query("SELECT COALESCE(SUM(lr.totalDays), 0.0) FROM LeaveRequest lr WHERE lr.employeeId = :employeeId " +
           "AND lr.status = 'PENDING' AND (UPPER(lr.leaveType) = UPPER(:leaveType) OR UPPER(lr.leaveType) = UPPER(CONCAT(:leaveType, '_LEAVE')) OR UPPER(lr.leaveType) = UPPER(REPLACE(:leaveType, '_LEAVE', ''))) AND EXTRACT(YEAR FROM lr.startDate) = :year")
    Double sumPendingLeaves(@Param("employeeId") Long employeeId,
                            @Param("leaveType") String leaveType,
                            @Param("year") int year);

    /**
     * Single-trip aggregation query that groups all pending leaves by leaveType for a given employee and year.
     * Replaces 5 sequential database calls with 1 unified database trip.
     */
    @Query("SELECT UPPER(lr.leaveType), COALESCE(SUM(lr.totalDays), 0.0) FROM LeaveRequest lr " +
           "WHERE lr.employeeId = :employeeId AND lr.status = 'PENDING' " +
           "AND EXTRACT(YEAR FROM lr.startDate) = :year " +
           "GROUP BY lr.leaveType")
    List<Object[]> sumPendingLeavesGroupedByType(@Param("employeeId") Long employeeId,
                                                @Param("year") int year);

    /**
     * Single-trip query that joins LeaveRequest with Employee to fetch pending leaves
     * with employee names without loading all employees into memory.
     */
    @Query("SELECT lr.id, CONCAT(e.firstName, ' ', e.lastName), CAST(lr.startDate AS string), CAST(lr.endDate AS string), COALESCE(lr.reason, 'N/A') " +
           "FROM LeaveRequest lr, Employee e " +
           "WHERE lr.employeeId = e.id AND lr.status IN ('PENDING', 'CANCEL_REQUESTED') " +
           "ORDER BY lr.createdAt DESC")
    List<Object[]> findPendingLeavesWithEmployeeDetails(org.springframework.data.domain.Pageable pageable);

    @Query("SELECT lr.id, CONCAT(e.firstName, ' ', e.lastName), CAST(lr.startDate AS string), CAST(lr.endDate AS string), COALESCE(lr.reason, 'N/A') " +
           "FROM LeaveRequest lr, Employee e " +
           "WHERE lr.employeeId = e.id AND e.manager.id = :managerId AND lr.status IN ('PENDING', 'CANCEL_REQUESTED') " +
           "ORDER BY lr.createdAt DESC")
    List<Object[]> findPendingLeavesForManager(@Param("managerId") Long managerId, org.springframework.data.domain.Pageable pageable);

    @Query("SELECT COALESCE(SUM(lr.totalDays), 0.0) FROM LeaveRequest lr WHERE lr.employeeId = :employeeId " +
           "AND lr.status = 'PENDING' AND UPPER(lr.leaveType) IN ('EARNED', 'EARNED_LEAVE') " +
           "AND EXTRACT(YEAR FROM lr.startDate) = :year AND lr.startDate <= :expiryDate")
    Double sumPendingEarnedLeavesPreExpiry(@Param("employeeId") Long employeeId,
                                          @Param("year") int year,
                                          @Param("expiryDate") LocalDate expiryDate);

    @Query("SELECT COALESCE(SUM(lr.totalDays), 0.0) FROM LeaveRequest lr WHERE lr.employeeId = :employeeId " +
           "AND lr.status = 'PENDING' AND UPPER(lr.leaveType) IN ('EARNED', 'EARNED_LEAVE') " +
           "AND EXTRACT(YEAR FROM lr.startDate) = :year AND lr.startDate > :expiryDate")
    Double sumPendingEarnedLeavesPostExpiry(@Param("employeeId") Long employeeId,
                                           @Param("year") int year,
                                           @Param("expiryDate") LocalDate expiryDate);
}

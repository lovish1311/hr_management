package com.example.hr_management_backend.features.dashboard.service;

import com.example.hr_management_backend.features.attendance.repository.AttendanceRepository;
import com.example.hr_management_backend.features.dashboard.dto.DashboardStatsResponse;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.leaves.repository.LeaveRequestRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

@Service
@RequiredArgsConstructor
@Slf4j
public class DashboardServiceImpl implements DashboardService {

    private final EmployeeRepository employeeRepository;
    private final AttendanceRepository attendanceRepository;
    private final LeaveRequestRepository leaveRequestRepository;

    @Qualifier("dbExecutor")
    private final Executor dbExecutor;

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public DashboardStatsResponse getDashboardStats() {
        LocalDate today = LocalDate.now();

        // ── ROLE ISOLATION GUARD ──────────────────────────────────────────
        // Personal leave reasons and pending leave lists are reserved for managers and HR/Admins
        org.springframework.security.core.Authentication auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        boolean isElevated = false;
        boolean hasLeaveApproveAll = false;
        boolean isManager = false;
        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal())) {
            isElevated = auth.getAuthorities().stream().anyMatch(a ->
                    "ROLE_SUPER_ADMIN".equals(a.getAuthority())
                    || "ROLE_ADMIN".equals(a.getAuthority())
                    || "ROLE_HR".equals(a.getAuthority())
            );
            hasLeaveApproveAll = auth.getAuthorities().stream().anyMatch(a ->
                    "LEAVE_APPROVE_ALL".equals(a.getAuthority())
            );
            isManager = auth.getAuthorities().stream().anyMatch(a -> "ROLE_MANAGER".equals(a.getAuthority()));
        }
        final boolean canViewAllPending = isElevated || hasLeaveApproveAll;
        final Long managerId = (!canViewAllPending && isManager && auth != null)
                ? employeeRepository.findByEmail(auth.getName()).map(e -> e.getId()).orElse(null)
                : null;
        final boolean canViewPendingLeaves = canViewAllPending || managerId != null;

        // ── PARALLEL QUERY EXECUTION ──────────────────────────────────────────
        // 1. Total active employees count (excludes TERMINATED/INACTIVE)
        CompletableFuture<Integer> totalEmployeesFuture = CompletableFuture.supplyAsync(
                () -> (int) employeeRepository.countActiveEmployees(),
                dbExecutor
        );

        // 2. Present today count (includes PRESENT, LATE, WFH, HALF_DAY, and worked HALF_DAY_LEAVE)
        CompletableFuture<Integer> presentTodayFuture = CompletableFuture.supplyAsync(
                () -> (int) attendanceRepository.countPresentOnDate(today),
                dbExecutor
        );

        // 3. On-leave today count (DISTINCT employees, excluding time-based passes & WFH)
        CompletableFuture<Integer> onLeaveTodayFuture = CompletableFuture.supplyAsync(
                () -> leaveRequestRepository.countActiveLeavesOnDate(today),
                dbExecutor
        );

        // 4. Pending leaves with employee names in a SINGLE DB JOIN trip (bounded & role-scoped)
        CompletableFuture<List<DashboardStatsResponse.PendingLeaveDto>> pendingLeavesFuture = canViewPendingLeaves
                ? CompletableFuture.supplyAsync(
                        () -> {
                            org.springframework.data.domain.Pageable top20 = org.springframework.data.domain.PageRequest.of(0, 20);
                            List<Object[]> rows = canViewAllPending
                                    ? leaveRequestRepository.findPendingLeavesWithEmployeeDetails(top20)
                                    : leaveRequestRepository.findPendingLeavesForManager(managerId, top20);
                            List<DashboardStatsResponse.PendingLeaveDto> list = new ArrayList<>(rows.size());
                            for (Object[] row : rows) {
                                if (row != null && row.length >= 5) {
                                    Long id = row[0] instanceof Number ? ((Number) row[0]).longValue() : null;
                                    String empName = row[1] != null ? row[1].toString() : "Employee";
                                    String startDate = row[2] != null ? row[2].toString() : "";
                                    String endDate = row[3] != null ? row[3].toString() : "";
                                    String reason = row[4] != null ? row[4].toString() : "N/A";

                                    list.add(DashboardStatsResponse.PendingLeaveDto.builder()
                                            .id(id)
                                            .employeeName(empName)
                                            .startDate(startDate)
                                            .endDate(endDate)
                                            .reason(reason)
                                            .build());
                                }
                            }
                            return list;
                        },
                        dbExecutor
                )
                : CompletableFuture.completedFuture(Collections.emptyList());

        try {
            // Await all parallel futures concurrently inside try block
            CompletableFuture.allOf(totalEmployeesFuture, presentTodayFuture, onLeaveTodayFuture, pendingLeavesFuture).join();

            return DashboardStatsResponse.builder()
                    .totalEmployees(totalEmployeesFuture.get())
                    .presentToday(presentTodayFuture.get())
                    .onLeaveToday(onLeaveTodayFuture.get())
                    .pendingLeaves(pendingLeavesFuture.get())
                    .build();
        } catch (Exception e) {
            log.error("Error collecting parallel dashboard metrics", e);
            throw new RuntimeException("Failed to compute dashboard stats", e);
        }
    }
}

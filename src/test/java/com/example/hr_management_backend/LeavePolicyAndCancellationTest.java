package com.example.hr_management_backend;

import com.example.hr_management_backend.core.security.CustomUserDetailsService;
import com.example.hr_management_backend.features.attendance.model.Attendance;
import com.example.hr_management_backend.features.attendance.repository.AttendanceRepository;
import com.example.hr_management_backend.features.attendance.service.AttendanceService;
import com.example.hr_management_backend.features.auth.model.User;
import com.example.hr_management_backend.features.auth.repository.UserRepository;
import com.example.hr_management_backend.features.employees.dto.lifecycle.RelieveEmployeeRequest;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.employees.service.EmployeeLifecycleService;
import com.example.hr_management_backend.features.employees.service.EmployeeService;
import com.example.hr_management_backend.features.leaves.dto.LeaveRequestDto;
import com.example.hr_management_backend.features.leaves.model.LeaveBalance;
import com.example.hr_management_backend.features.leaves.model.LeaveRequest;
import com.example.hr_management_backend.features.leaves.model.EmployeeLeaveQuota;
import com.example.hr_management_backend.features.leaves.repository.EmployeeLeaveQuotaRepository;
import com.example.hr_management_backend.features.leaves.repository.LeaveBalanceRepository;
import com.example.hr_management_backend.features.leaves.repository.LeaveRequestRepository;
import com.example.hr_management_backend.features.leaves.service.LeaveService;
import com.example.hr_management_backend.features.holidays.model.Holiday;
import com.example.hr_management_backend.features.holidays.model.HolidayList;
import com.example.hr_management_backend.features.holidays.repository.HolidayListRepository;
import com.example.hr_management_backend.features.holidays.repository.HolidayRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
public class LeavePolicyAndCancellationTest {

    @Autowired
    private LeaveService leaveService;

    @Autowired
    private LeaveRequestRepository leaveRequestRepository;

    @Autowired
    private LeaveBalanceRepository leaveBalanceRepository;

    @Autowired
    private EmployeeLeaveQuotaRepository employeeLeaveQuotaRepository;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private HolidayRepository holidayRepository;

    @Autowired
    private HolidayListRepository holidayListRepository;

    @Autowired
    private AttendanceService attendanceService;

    @Autowired
    private AttendanceRepository attendanceRepository;

    @Autowired
    private EmployeeService employeeService;

    @Autowired
    private EmployeeLifecycleService employeeLifecycleService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CustomUserDetailsService customUserDetailsService;

    private Employee testEmployee;
    private Employee hrManager;

    @BeforeEach
    void setUp() {
        leaveRequestRepository.deleteAll();
        
        testEmployee = employeeRepository.findByEmail("lovish.test@company.com").orElseGet(() -> {
            Employee emp = Employee.builder()
                    .firstName("Lovish")
                    .lastName("Test")
                    .email("lovish.test@company.com")
                    .department("Engineering")
                    .role("EMPLOYEE")
                    .build();
            return employeeRepository.save(emp);
        });

        hrManager = employeeRepository.findByEmail("hr.test@company.com").orElseGet(() -> {
            Employee emp = Employee.builder()
                    .firstName("HR")
                    .lastName("Manager")
                    .email("hr.test@company.com")
                    .department("HR")
                    .role("HR")
                    .build();
            return employeeRepository.save(emp);
        });

        // Initialize fresh balance for testing
        LeaveBalance balance = leaveService.getOrCreateLeaveBalance(testEmployee.getId(), LocalDate.now().getYear());
        balance.setCasualLeaveQuota(6.0);
        balance.setCasualLeaveUsed(0.0);
        balance.setSickLeaveQuota(6.0);
        balance.setSickLeaveUsed(0.0);
        balance.setEarnedLeaveQuota(6.0);
        balance.setEarnedLeaveUsed(0.0);
        balance.setWorkFromHomeQuota(0.0);
        balance.setWorkFromHomeUsed(0.0);
        leaveBalanceRepository.save(balance);
    }

    @Test
    @DisplayName("Scenario 1: Employee applies for pending leave and cancels it before manager review — balance unaffected")
    void testCancelPendingLeaveRequest() {
        LeaveRequest request = LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("CASUAL")
                .startDate(LocalDate.now().plusDays(1))
                .endDate(LocalDate.now().plusDays(2))
                .startSession("Session 1")
                .endSession("Session 2")
                .reason("Personal work")
                .build();

        LeaveRequest saved = leaveService.applyForLeave(request);
        assertEquals("PENDING", saved.getStatus());
        assertEquals(2.0, saved.getTotalDays());

        // Cancel request
        LeaveRequest cancelled = leaveService.cancelLeaveRequest(saved.getId(), testEmployee.getId());
        assertEquals("CANCELLED", cancelled.getStatus());

        // Verify balance unaffected
        LeaveBalance balance = leaveService.getOrCreateLeaveBalance(testEmployee.getId(), LocalDate.now().getYear());
        assertEquals(6.0, balance.getCasualLeaveRemaining());
    }

    @Test
    @DisplayName("Scenario 2: Employee applies, Manager approves, then Employee initiates cancel — enters CANCEL_REQUESTED (no refund) until Manager approves")
    void testCancelApprovedLeaveRequestRefundsBalance() {
        LocalDate nextMon = LocalDate.now().with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY));
        if (nextMon.plusDays(1).getYear() != LocalDate.now().getYear()) {
            nextMon = LocalDate.of(LocalDate.now().getYear(), 2, 1).with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        }
        LeaveRequest request = LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("SICK")
                .startDate(nextMon)
                .endDate(nextMon.plusDays(1))
                .startSession("Session 1")
                .endSession("Session 2")
                .reason("Medical appointment")
                .build();

        LeaveRequest saved = leaveService.applyForLeave(request);

        // Manager approves
        LeaveRequest approved = leaveService.updateStatus(saved.getId(), "APPROVED", null, hrManager.getId());
        assertEquals("APPROVED", approved.getStatus());

        LeaveBalance balanceAfterApprove = leaveService.getOrCreateLeaveBalance(testEmployee.getId(), LocalDate.now().getYear());
        assertEquals(2.0, balanceAfterApprove.getSickLeaveUsed());
        assertEquals(4.0, balanceAfterApprove.getSickLeaveRemaining());

        // 1. Employee self-initiates cancel on APPROVED leave -> enters CANCEL_REQUESTED
        LeaveRequest cancelRequested = leaveService.cancelLeaveRequest(saved.getId(), testEmployee.getId());
        assertEquals("CANCEL_REQUESTED", cancelRequested.getStatus(), "Employee cancel on APPROVED leave must require Manager review");

        // Balance MUST NOT be refunded yet while awaiting manager approval
        LeaveBalance balancePendingReview = leaveService.getOrCreateLeaveBalance(testEmployee.getId(), LocalDate.now().getYear());
        assertEquals(2.0, balancePendingReview.getSickLeaveUsed(), "Days must remain deducted while in CANCEL_REQUESTED");

        // 2. Manager reviews and approves the cancellation request -> transitions to CANCELLED and refunds balance
        LeaveRequest finalCancelled = leaveService.cancelLeaveRequest(saved.getId(), hrManager.getId());
        assertEquals("CANCELLED", finalCancelled.getStatus());

        LeaveBalance balanceAfterCancel = leaveService.getOrCreateLeaveBalance(testEmployee.getId(), LocalDate.now().getYear());
        assertEquals(0.0, balanceAfterCancel.getSickLeaveUsed(), "Used days must be refunded once Manager approves cancellation");
        assertEquals(6.0, balanceAfterCancel.getSickLeaveRemaining());
    }

    @Test
    @DisplayName("Scenario 3: Short leave and time-based permissions — permitted up to 2 hours with 0 days deduction")
    void testShortLeaveMonthlyQuotaPenalty() {
        LocalDate currentMonth = LocalDate.now();

        // Short Leave 1 (1 hour)
        LeaveRequest req1 = LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("SHORT_BREAK")
                .startDate(currentMonth.withDayOfMonth(2))
                .endDate(currentMonth.withDayOfMonth(2))
                .startTime(LocalTime.of(10, 0))
                .endTime(LocalTime.of(11, 0))
                .reason("Bank work")
                .build();
        LeaveRequest savedReq1 = leaveService.applyForLeave(req1);
        assertEquals(0.0, savedReq1.getTotalDays());

        // Short Leave exceeding 2 hours throws exception
        LeaveRequest reqExcess = LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("SHORT_BREAK")
                .startDate(currentMonth.withDayOfMonth(10))
                .endDate(currentMonth.withDayOfMonth(10))
                .startTime(LocalTime.of(10, 0))
                .endTime(LocalTime.of(13, 0)) // 3 hours > 2 hours
                .reason("Long errands")
                .build();

        assertThrows(IllegalStateException.class, () -> leaveService.applyForLeave(reqExcess));
    }

    @Test
    @DisplayName("Scenario 4: Two half-day leaves (Session 1 & Session 2) on the same date are both permitted to get published")
    void testAllowTwoHalfDaysOnSameDate() {
        LocalDate targetDate = LocalDate.now().plusDays(15);

        // 1. Apply Session 1 (Morning half day: 0.5 days)
        LeaveRequest s1Request = LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("CASUAL")
                .startDate(targetDate)
                .endDate(targetDate)
                .startSession("Session 1")
                .endSession("Session 1")
                .reason("Morning doctor appointment")
                .build();

        LeaveRequest s1Saved = leaveService.applyForLeave(s1Request);
        assertNotNull(s1Saved.getId());
        assertEquals("PENDING", s1Saved.getStatus());
        assertEquals(0.5, s1Saved.getTotalDays(), "Session 1 request must compute to 0.5 days");

        // 2. Apply Session 2 (Afternoon half day: 0.5 days) on the exact same date
        LeaveRequest s2Request = LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("CASUAL")
                .startDate(targetDate)
                .endDate(targetDate)
                .startSession("Session 2")
                .endSession("Session 2")
                .reason("Afternoon family event")
                .build();

        LeaveRequest s2Saved = leaveService.applyForLeave(s2Request);
        assertNotNull(s2Saved.getId());
        assertEquals("PENDING", s2Saved.getStatus());
        assertEquals(0.5, s2Saved.getTotalDays(), "Session 2 request must compute to 0.5 days");

        // 3. Attempting to apply a DUPLICATE Session 1 on the same date must fail
        LeaveRequest s1Duplicate = LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("CASUAL")
                .startDate(targetDate)
                .endDate(targetDate)
                .startSession("Session 1")
                .endSession("Session 1")
                .reason("Another morning leave")
                .build();

        IllegalStateException exDuplicate = assertThrows(IllegalStateException.class,
                () -> leaveService.applyForLeave(s1Duplicate),
                "Applying a duplicate Session 1 must be rejected by SessionOverlapRule");
        assertTrue(exDuplicate.getMessage().contains("Leave conflict") || exDuplicate.getMessage().contains("overlapping"),
                "Exception message must describe conflict: " + exDuplicate.getMessage());

        // 4. Attempting to apply a Full Day on that same date must also fail
        LeaveRequest fullDayRequest = LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("CASUAL")
                .startDate(targetDate)
                .endDate(targetDate)
                .startSession("Session 1")
                .endSession("Session 2")
                .reason("Full day leave conflict")
                .build();

        assertThrows(IllegalStateException.class,
                () -> leaveService.applyForLeave(fullDayRequest),
                "Applying a full-day leave over existing half-day leaves must be rejected");

        // 5. If Session 1 is cancelled, a new Session 1 must now be permitted
        leaveService.cancelLeaveRequest(s1Saved.getId(), testEmployee.getId());
        LeaveRequest s1Reapplied = leaveService.applyForLeave(s1Duplicate);
        assertNotNull(s1Reapplied.getId());
        assertEquals("PENDING", s1Reapplied.getStatus());
    }

    @Test
    @DisplayName("Scenario 5: HR applies RESTRICTED_HOLIDAY and COMP_OFF on behalf of employee — deducts correct quotas, not Casual Leave")
    void testApplyOnBehalfByHrRestrictedHolidayAndCompOff() {
        int year = LocalDate.now().getYear();
        LocalDate nextMon = LocalDate.now().with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY));
        if (nextMon.plusDays(14).getYear() != year) {
            nextMon = LocalDate.of(year, 3, 1).with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        }
        LocalDate testDate = nextMon.plusDays(7);

        // Seed active published restricted holiday on testDate for policy validation
        HolidayList hl = holidayListRepository.findAll().stream()
                .filter(l -> Integer.valueOf(year).equals(l.getYear()) && "ALL".equalsIgnoreCase(l.getApplicableGroup()))
                .findFirst()
                .orElseGet(() -> holidayListRepository.save(HolidayList.builder()
                        .name("Test List " + year)
                        .year(year)
                        .applicableGroup("ALL")
                        .active(true)
                        .published(true)
                        .build()));
        hl.setPublished(true);
        hl.setActive(true);
        hl.setApplicableGroup("ALL");
        holidayListRepository.save(hl);

        holidayRepository.save(Holiday.builder()
                .holidayListId(hl.getId())
                .name("Festival Celebration")
                .date(testDate)
                .type("RESTRICTED")
                .active(true)
                .build());

        // Reset balances
        LeaveBalance balance = leaveService.getOrCreateLeaveBalance(testEmployee.getId(), year);
        balance.setCasualLeaveQuota(6.0);
        balance.setCasualLeaveUsed(0.0);
        balance.setRestrictedHolidayQuota(2.0);
        balance.setRestrictedHolidayUsed(0.0);
        leaveBalanceRepository.save(balance);

        // 1. HR logs a RESTRICTED_HOLIDAY on behalf of the employee
        LeaveRequest rhRequest = LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("RESTRICTED_HOLIDAY")
                .startDate(testDate)
                .endDate(testDate)
                .reason("Festival celebration")
                .build();

        LeaveRequest rhSaved = leaveService.applyOnBehalfByHr(rhRequest);
        assertNotNull(rhSaved.getId());
        assertEquals("APPROVED", rhSaved.getStatus());
        assertEquals(1.0, rhSaved.getTotalDays());

        // Verify: Restricted Holiday quota deducted by 1.0; Casual Leave remains completely untouched (0.0 used)
        LeaveBalance balanceAfterRh = leaveService.getOrCreateLeaveBalance(testEmployee.getId(), year);
        assertEquals(1.0, balanceAfterRh.getRestrictedHolidayUsed(), "Restricted holiday used must be incremented by 1.0");
        assertEquals(1.0, balanceAfterRh.getRestrictedHolidayRemaining(), "Restricted holiday remaining must be 1.0");
        assertEquals(0.0, balanceAfterRh.getCasualLeaveUsed(), "Casual leave used must strictly remain 0.0");
        assertEquals(6.0, balanceAfterRh.getCasualLeaveRemaining(), "Casual leave remaining must strictly remain 6.0");

        // 2. Set up dynamic EmployeeLeaveQuota for COMP_OFF (e.g. 2.0 days earned from weekend work)
        EmployeeLeaveQuota compOffQuota = employeeLeaveQuotaRepository
                .findByEmployeeIdAndYearAndLeaveType(testEmployee.getId(), year, "COMP_OFF")
                .orElseGet(() -> EmployeeLeaveQuota.builder()
                        .employeeId(testEmployee.getId())
                        .year(year)
                        .leaveType("COMP_OFF")
                        .quota(2.0)
                        .used(0.0)
                        .build());
        compOffQuota.setQuota(2.0);
        compOffQuota.setUsed(0.0);
        employeeLeaveQuotaRepository.save(compOffQuota);

        // 3. HR logs a COMP_OFF on behalf of the employee
        LocalDate compOffDate = testDate.plusDays(3); // Thursday in same week
        LeaveRequest compOffRequest = LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("COMP_OFF")
                .startDate(compOffDate)
                .endDate(compOffDate)
                .reason("Compensatory off for Saturday deployment")
                .build();

        LeaveRequest compOffSaved = leaveService.applyOnBehalfByHr(compOffRequest);
        assertNotNull(compOffSaved.getId());
        assertEquals("APPROVED", compOffSaved.getStatus());
        assertEquals(1.0, compOffSaved.getTotalDays());

        // Verify: Dynamic EmployeeLeaveQuota used is 1.0, and Casual Leave is STILL untouched
        EmployeeLeaveQuota quotaAfter = employeeLeaveQuotaRepository
                .findByEmployeeIdAndYearAndLeaveType(testEmployee.getId(), year, "COMP_OFF")
                .orElseThrow();
        assertEquals(1.0, quotaAfter.getUsed(), "Comp-off dynamic quota used must be incremented to 1.0");
        assertEquals(1.0, quotaAfter.getRemaining(), "Comp-off dynamic quota remaining must be 1.0");

        LeaveBalance balanceAfterCompOff = leaveService.getOrCreateLeaveBalance(testEmployee.getId(), year);
        assertEquals(0.0, balanceAfterCompOff.getCasualLeaveUsed(), "Casual leave used must still remain 0.0");
        assertEquals(6.0, balanceAfterCompOff.getCasualLeaveRemaining(), "Casual leave remaining must still remain 6.0");
    }

    @Test
    @DisplayName("Regression: Intra-day time-based permissions reject multi-day date spans")
    void testTimeBasedPermissionRejectsMultiDaySpan() {
        LocalDate nextMon = LocalDate.now().with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY));
        if (nextMon.plusDays(1).getYear() != LocalDate.now().getYear()) {
            nextMon = LocalDate.of(LocalDate.now().getYear(), 2, 1).with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        }

        LeaveRequest multiDayBreak = LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("SHORT_BREAK")
                .startDate(nextMon)
                .endDate(nextMon.plusDays(1))
                .startTime(LocalTime.of(10, 0))
                .endTime(LocalTime.of(11, 0))
                .reason("Multi-day short break exploit attempt")
                .build();

        assertThrows(IllegalArgumentException.class, () -> leaveService.applyForLeave(multiDayBreak));
    }

    @Test
    @DisplayName("Regression: LOP leave type is treated as UNPAID (never deducts Casual balance) and CANCEL_REQUESTED stays active")
    void testLopDoesNotDeductCasualAndCancelRequestedRemainsActive() {
        int year = LocalDate.now().getYear();
        LeaveBalance bal = leaveService.getOrCreateLeaveBalance(testEmployee.getId(), year);
        bal.setCasualLeaveQuota(6.0);
        bal.setCasualLeaveUsed(6.0); // 0 casual remaining
        leaveBalanceRepository.save(bal);

        LocalDate nextMon = LocalDate.now().with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY));
        if (nextMon.plusDays(3).getYear() != year) {
            nextMon = LocalDate.of(year, 2, 1).with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        }

        // Apply LOP even when Casual balance = 0 -> must succeed without touching Casual
        LeaveRequest lopReq = LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("LOP")
                .startDate(nextMon)
                .endDate(nextMon)
                .reason("Unpaid day off")
                .build();
        LeaveRequest savedLop = leaveService.applyForLeave(lopReq);
        LeaveRequest approvedLop = leaveService.updateStatus(savedLop.getId(), "APPROVED", null, hrManager.getId());
        assertEquals("APPROVED", approvedLop.getStatus());

        LeaveBalance afterLop = leaveService.getOrCreateLeaveBalance(testEmployee.getId(), year);
        assertEquals(6.0, afterLop.getCasualLeaveUsed(), "Casual leave used must stay 6.0 for LOP");

        // Employee requests cancellation -> status is CANCEL_REQUESTED, still counted as effective approved leave
        LeaveRequest cancelReq = leaveService.cancelLeaveRequest(approvedLop.getId(), testEmployee.getId());
        assertEquals("CANCEL_REQUESTED", cancelReq.getStatus());
        assertTrue(leaveRequestRepository.isEmployeeOnApprovedLeave(testEmployee.getId(), nextMon));
        assertFalse(leaveRequestRepository.findApprovedLeavesForEmployeeInRange(testEmployee.getId(), nextMon, nextMon).isEmpty());
    }

    private LocalDate nextWeekday(int minDaysAhead) {
        LocalDate d = LocalDate.now().plusDays(minDaysAhead);
        while (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) {
            d = d.plusDays(1);
        }
        return d;
    }

    @Test
    @DisplayName("Case 37: End-to-End Cancellation Rejection vs Approval updates Attendance via LeaveEventListener")
    void testCancellationRejectionVsApprovalEndToEndAttendanceSync() {
        Employee emp = employeeRepository.save(Employee.builder()
                .firstName("CancelSync")
                .lastName("Emp")
                .email("cancelsync." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-37-" + UUID.randomUUID().toString().substring(0, 6))
                .department("Engineering")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .build());
        attendanceRepository.findByEmployeeIdAndDate(emp.getId(), LocalDate.now()).ifPresent(attendanceRepository::delete);

        LocalDate today = LocalDate.now();
        LeaveRequest sb = leaveService.applyForLeave(LeaveRequest.builder()
                .employeeId(emp.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(10, 0))
                .endTime(LocalTime.of(12, 0))
                .reason("Dentist")
                .build());
        leaveService.updateStatus(sb.getId(), "APPROVED", null, hrManager.getId());

        attendanceService.checkIn(emp.getId(), LocalTime.of(11, 30));
        Attendance out = attendanceService.checkOut(emp.getId(), LocalTime.of(19, 0));
        assertEquals("PRESENT", out.getStatus());

        // Self-cancel -> CANCEL_REQUESTED -> Manager rejects cancellation -> stays APPROVED & PRESENT
        LeaveRequest reqCancel = leaveService.cancelLeaveRequest(sb.getId(), emp.getId());
        assertEquals("CANCEL_REQUESTED", reqCancel.getStatus());
        LeaveRequest deniedCancel = leaveService.updateStatus(sb.getId(), "APPROVED", "Need audit trail", hrManager.getId());
        assertEquals("APPROVED", deniedCancel.getStatus());
        assertEquals("PRESENT", attendanceRepository.findByEmployeeIdAndDate(emp.getId(), today).orElseThrow().getStatus());

        // Self-cancel again -> Manager approves cancellation -> LeaveWithdrawnEvent flips attendance to LATE
        leaveService.cancelLeaveRequest(sb.getId(), emp.getId());
        LeaveRequest approvedCancel = leaveService.updateStatus(sb.getId(), "CANCELLED", "Approved", hrManager.getId());
        assertEquals("CANCELLED", approvedCancel.getStatus());
        assertEquals("LATE", attendanceRepository.findByEmployeeIdAndDate(emp.getId(), today).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("Case 38: withdrawApprovedLeave blocks self CANCEL_REQUESTED, blocks peer withdrawal, and preserves Casual on LOP")
    void testWithdrawSecurityAndLopBalanceIntegrity() {
        LocalDate futureDay = nextWeekday(10);
        LocalDate lopDay = nextWeekday(14);
        int year = futureDay.getYear();

        LeaveBalance init = leaveService.getOrCreateLeaveBalance(testEmployee.getId(), year);
        init.setCasualLeaveQuota(10.0);
        init.setCasualLeaveUsed(2.0);
        leaveBalanceRepository.save(init);

        Employee randomPeer = employeeRepository.save(Employee.builder()
                .firstName("Peer")
                .lastName("Actor")
                .email("peer." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-38-" + UUID.randomUUID().toString().substring(0, 6))
                .department("Engineering")
                .role("EMPLOYEE")
                .build());

        LeaveRequest casualPending = leaveService.applyForLeave(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("CASUAL")
                .startDate(futureDay)
                .endDate(futureDay)
                .reason("Personal")
                .build());

        assertThrows(AccessDeniedException.class,
                () -> leaveService.withdrawApprovedLeave(casualPending.getId(), randomPeer.getId()),
                "Unrelated peer cannot withdraw another employee's leave");

        leaveService.updateStatus(casualPending.getId(), "APPROVED", null, hrManager.getId());
        leaveService.cancelLeaveRequest(casualPending.getId(), testEmployee.getId()); // CANCEL_REQUESTED

        assertThrows(IllegalStateException.class,
                () -> leaveService.withdrawApprovedLeave(casualPending.getId(), testEmployee.getId()),
                "Employee cannot self-withdraw a CANCEL_REQUESTED leave to bypass manager review");

        // HR withdraws CANCEL_REQUESTED -> refunds the 1.0 casual day cleanly back to 2.0
        LeaveRequest hrWithdrawn = leaveService.withdrawApprovedLeave(casualPending.getId(), hrManager.getId());
        assertEquals("WITHDRAWN", hrWithdrawn.getStatus());
        assertEquals(2.0, leaveService.getOrCreateLeaveBalance(testEmployee.getId(), year).getCasualLeaveUsed());

        // Approved LOP leave withdrawn by HR must NOT decrement casualLeaveUsed (2.0 must stay 2.0)
        LeaveRequest lopReq = leaveService.applyForLeave(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("LOP")
                .startDate(lopDay)
                .endDate(lopDay)
                .reason("Unpaid day")
                .build());
        leaveService.updateStatus(lopReq.getId(), "APPROVED", null, hrManager.getId());
        leaveService.withdrawApprovedLeave(lopReq.getId(), hrManager.getId());
        assertEquals(2.0, leaveService.getOrCreateLeaveBalance(testEmployee.getId(), year).getCasualLeaveUsed(),
                "Withdrawing LOP leave must never corrupt Casual leave balance");
    }

    @Test
    @DisplayName("Case 39: Deleted Manager profile detaches subordinates safely, blocks ghost approval, and falls back to HR/Admin")
    void testDeletedManagerDetachesReporteesAndBlocksGhostApprover() {
        String mgrEmail = "deleted.mgr." + UUID.randomUUID() + "@company.com";
        Employee mgr = employeeRepository.save(Employee.builder()
                .firstName("Ghost")
                .lastName("Manager")
                .email(mgrEmail)
                .employeeCode("MGR-39-" + UUID.randomUUID().toString().substring(0, 6))
                .department("Engineering")
                .role("MANAGER")
                .status("ACTIVE")
                .build());
        userRepository.save(User.builder()
                .email(mgrEmail)
                .password("encoded")
                .role("ROLE_MANAGER")
                .employeeId(mgr.getId())
                .isActivated(true)
                .accountStatus("ACTIVE")
                .build());
        Employee sub = employeeRepository.save(Employee.builder()
                .firstName("Sub")
                .lastName("Reportee")
                .email("sub.39." + UUID.randomUUID() + "@company.com")
                .employeeCode("SUB-39-" + UUID.randomUUID().toString().substring(0, 6))
                .department("Engineering")
                .role("EMPLOYEE")
                .status("ACTIVE")
                .manager(mgr)
                .build());

        LocalDate d1 = nextWeekday(18);
        LeaveRequest pending = leaveService.applyForLeave(LeaveRequest.builder()
                .employeeId(sub.getId())
                .leaveType("CASUAL")
                .startDate(d1)
                .endDate(d1)
                .reason("Before manager deletion")
                .build());
        assertEquals(mgr.getId(), pending.getApprovedBy());

        // Delete manager who has active subordinate & pending approval -> must succeed without FK exception!
        Long deletedMgrId = mgr.getId();
        employeeService.deleteEmployee(deletedMgrId);

        assertFalse(customUserDetailsService.isAccountActive(mgrEmail));
        Employee reloadedSub = employeeRepository.findById(sub.getId()).orElseThrow();
        assertNull(reloadedSub.getManager(), "Subordinate manager must be detached upon manager deletion");
        LeaveRequest reloadedPending = leaveRequestRepository.findById(pending.getId()).orElseThrow();
        assertNull(reloadedPending.getApprovedBy(), "Open request approvedBy must fall back to HR/Admin pool (null)");

        assertThrows(AccessDeniedException.class,
                () -> leaveService.updateStatus(pending.getId(), "APPROVED", null, deletedMgrId),
                "Deleted manager ID must never silently escalate to admin fallback");

        // HR/Admin still successfully approves the orphaned request
        LeaveRequest hrApproved = leaveService.updateStatus(pending.getId(), "APPROVED", "HR took over", hrManager.getId());
        assertEquals("APPROVED", hrApproved.getStatus());

        // Subordinate applying after manager removal routes cleanly without error (approvedBy = null)
        LocalDate d2 = nextWeekday(22);
        LeaveRequest afterDeleteReq = leaveService.applyForLeave(LeaveRequest.builder()
                .employeeId(sub.getId())
                .leaveType("SICK")
                .startDate(d2)
                .endDate(d2)
                .reason("Post manager deletion")
                .build());
        assertNull(afterDeleteReq.getApprovedBy());
    }

    @Test
    @DisplayName("Case 40: Terminated Manager via updateEmployee detaches subordinates and blocks terminated actor approval")
    void testTerminatedManagerViaUpdateEmployeeCannotApproveOrReceiveRouting() {
        String mgrEmail = "term.mgr." + UUID.randomUUID() + "@company.com";
        Employee mgr = employeeRepository.save(Employee.builder()
                .firstName("Term")
                .lastName("Manager")
                .email(mgrEmail)
                .employeeCode("MGR-40-" + UUID.randomUUID().toString().substring(0, 6))
                .department("Engineering")
                .role("MANAGER")
                .status("ACTIVE")
                .build());
        Employee sub = employeeRepository.save(Employee.builder()
                .firstName("Sub40")
                .lastName("Emp")
                .email("sub.40." + UUID.randomUUID() + "@company.com")
                .employeeCode("SUB-40-" + UUID.randomUUID().toString().substring(0, 6))
                .department("Engineering")
                .role("EMPLOYEE")
                .status("ACTIVE")
                .manager(mgr)
                .build());

        Employee terminationPatch = Employee.builder().status("TERMINATED").build();
        employeeService.updateEmployee(mgr.getId(), terminationPatch);

        assertFalse(customUserDetailsService.isAccountActive(mgrEmail));
        assertNull(employeeRepository.findById(sub.getId()).orElseThrow().getManager());

        LocalDate d = nextWeekday(26);
        LeaveRequest req = leaveService.applyForLeave(LeaveRequest.builder()
                .employeeId(sub.getId())
                .leaveType("CASUAL")
                .startDate(d)
                .endDate(d)
                .reason("After termination")
                .build());
        assertNull(req.getApprovedBy(), "Must not route to terminated manager");

        assertThrows(AccessDeniedException.class,
                () -> leaveService.updateStatus(req.getId(), "APPROVED", null, mgr.getId()),
                "Terminated manager cannot approve leaves");
    }

    @Test
    @DisplayName("Case 41: Relieving Manager hands over subordinate AND open PENDING/CANCEL_REQUESTED leaves to New Manager")
    void testRelieveManagerHandsOverPendingLeaveQueueToNewManager() {
        Employee oldMgr = employeeRepository.save(Employee.builder()
                .firstName("Old")
                .lastName("Mgr")
                .email("old.mgr." + UUID.randomUUID() + "@company.com")
                .employeeCode("MGR-41A-" + UUID.randomUUID().toString().substring(0, 6))
                .department("Engineering")
                .role("MANAGER")
                .status("ACTIVE")
                .build());
        Employee newMgr = employeeRepository.save(Employee.builder()
                .firstName("New")
                .lastName("Mgr")
                .email("new.mgr." + UUID.randomUUID() + "@company.com")
                .employeeCode("MGR-41B-" + UUID.randomUUID().toString().substring(0, 6))
                .department("Engineering")
                .role("MANAGER")
                .status("ACTIVE")
                .build());
        Employee sub = employeeRepository.save(Employee.builder()
                .firstName("Sub41")
                .lastName("Emp")
                .email("sub.41." + UUID.randomUUID() + "@company.com")
                .employeeCode("SUB-41-" + UUID.randomUUID().toString().substring(0, 6))
                .department("Engineering")
                .role("EMPLOYEE")
                .status("ACTIVE")
                .manager(oldMgr)
                .build());

        LocalDate d = nextWeekday(30);
        LeaveRequest pending = leaveService.applyForLeave(LeaveRequest.builder()
                .employeeId(sub.getId())
                .leaveType("CASUAL")
                .startDate(d)
                .endDate(d)
                .reason("Handover check")
                .build());
        assertEquals(oldMgr.getId(), pending.getApprovedBy());

        // Fails without newManagerIdForReportees
        assertThrows(IllegalStateException.class, () -> employeeLifecycleService.relieveEmployee(
                oldMgr.getId(),
                RelieveEmployeeRequest.builder().relievingDate(LocalDate.now()).reason("Resigned").build(),
                hrManager.getEmail()));

        // Reassigns reportee & pending leave to newMgr
        employeeLifecycleService.relieveEmployee(
                oldMgr.getId(),
                RelieveEmployeeRequest.builder().relievingDate(LocalDate.now()).newManagerIdForReportees(newMgr.getId()).reason("Resigned").build(),
                hrManager.getEmail());

        LeaveRequest handedOver = leaveRequestRepository.findById(pending.getId()).orElseThrow();
        assertEquals(newMgr.getId(), handedOver.getApprovedBy());
        List<LeaveRequestDto> newMgrQueue = leaveService.getPendingForManager(newMgr.getId());
        assertTrue(newMgrQueue.stream().anyMatch(dto -> dto.getId().equals(pending.getId())));

        assertThrows(AccessDeniedException.class,
                () -> leaveService.updateStatus(pending.getId(), "APPROVED", null, oldMgr.getId()));
        LeaveRequest approvedByNew = leaveService.updateStatus(pending.getId(), "APPROVED", "Approved by new manager", newMgr.getId());
        assertEquals("APPROVED", approvedByNew.getStatus());
    }

    @Test
    @DisplayName("Case 42: Same-day Session 1 + Session 2 Half-Days -> partial cancel refunds only 0.5 and syncs Attendance to HALF_DAY_LEAVE")
    void testTwoHalfDaysSameDayPartialCancelSyncsBalanceAndAttendance() {
        Employee emp = employeeRepository.save(Employee.builder()
                .firstName("HalfCombo")
                .lastName("User")
                .email("halfcombo." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-42-" + UUID.randomUUID().toString().substring(0, 6))
                .department("Engineering")
                .role("EMPLOYEE")
                .status("ACTIVE")
                .isAttendanceTracked(true)
                .build());

        LocalDate targetDay = nextWeekday(2);
        int year = targetDay.getYear();
        LeaveBalance bal = leaveService.getOrCreateLeaveBalance(emp.getId(), year);
        bal.setCasualLeaveQuota(10.0);
        bal.setSickLeaveQuota(10.0);
        leaveBalanceRepository.save(bal);

        LeaveRequest morningSick = leaveService.applyForLeave(LeaveRequest.builder()
                .employeeId(emp.getId())
                .leaveType("SICK")
                .startDate(targetDay)
                .endDate(targetDay)
                .startSession("Session 1")
                .endSession("Session 1")
                .totalDays(0.5)
                .reason("Morning doctor")
                .build());
        LeaveRequest afternoonCasual = leaveService.applyForLeave(LeaveRequest.builder()
                .employeeId(emp.getId())
                .leaveType("CASUAL")
                .startDate(targetDay)
                .endDate(targetDay)
                .startSession("Session 2")
                .endSession("Session 2")
                .totalDays(0.5)
                .reason("Afternoon errand")
                .build());

        leaveService.updateStatus(morningSick.getId(), "APPROVED", null, hrManager.getId());
        leaveService.updateStatus(afternoonCasual.getId(), "APPROVED", null, hrManager.getId());

        LeaveBalance bothApproved = leaveService.getOrCreateLeaveBalance(emp.getId(), year);
        assertEquals(0.5, bothApproved.getSickLeaveUsed());
        assertEquals(0.5, bothApproved.getCasualLeaveUsed());

        // Manager cancels only Session 2 Casual -> Casual refunded to 0.0, Sick stays 0.5, Attendance stays HALF_DAY_LEAVE
        leaveService.cancelLeaveRequest(afternoonCasual.getId(), hrManager.getId());

        LeaveBalance afterPartialCancel = leaveService.getOrCreateLeaveBalance(emp.getId(), year);
        assertEquals(0.5, afterPartialCancel.getSickLeaveUsed(), "Session 1 SICK half-day must stay deducted");
        assertEquals(0.0, afterPartialCancel.getCasualLeaveUsed(), "Cancelled Session 2 CASUAL half-day must be refunded");
        Attendance att = attendanceRepository.findByEmployeeIdAndDate(emp.getId(), targetDay).orElseThrow();
        assertEquals("HALF_DAY_LEAVE", att.getStatus(), "Attendance must transition cleanly from ON_LEAVE to HALF_DAY_LEAVE");
    }
}

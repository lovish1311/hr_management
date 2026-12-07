package com.example.hr_management_backend.features.employees.service;

import com.example.hr_management_backend.features.auth.model.User;
import com.example.hr_management_backend.features.auth.repository.UserRepository;
import com.example.hr_management_backend.features.employees.dto.EmployeeDetailDto;
import com.example.hr_management_backend.features.employees.dto.lifecycle.*;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.leaves.model.LeaveRequest;
import com.example.hr_management_backend.features.leaves.policy.rules.LifecycleLeavePolicyRule;
import com.example.hr_management_backend.features.payroll.model.SalaryStructure;
import com.example.hr_management_backend.features.payroll.repository.SalaryStructureRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
public class EmployeeLifecycleServiceTest {

    @Autowired
    private EmployeeLifecycleService lifecycleService;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private SalaryStructureRepository salaryStructureRepository;

    @Autowired
    private LifecycleLeavePolicyRule lifecycleLeavePolicyRule;

    @Autowired
    private com.example.hr_management_backend.features.leaves.repository.LeaveBalanceRepository leaveBalanceRepository;

    private Employee employee;
    private Employee manager;

    @BeforeEach
    void setUp() {
        manager = Employee.builder()
                .employeeCode("MGR9001")
                .firstName("Senior")
                .lastName("Manager")
                .email("mgr9001@example.com")
                .department("Engineering")
                .designation("Engineering Manager")
                .joiningDate(LocalDate.now().minusYears(3))
                .status("ACTIVE")
                .build();
        manager = employeeRepository.save(manager);

        employee = Employee.builder()
                .employeeCode("EMP9002")
                .firstName("Jane")
                .lastName("Doe")
                .email("jane.doe9002@example.com")
                .department("Engineering")
                .designation("Software Engineer")
                .joiningDate(LocalDate.now().minusMonths(2))
                .status("ACTIVE")
                .manager(manager)
                .isProbation(true)
                .probationStartDate(LocalDate.now().minusMonths(2))
                .probationDurationMonths(3)
                .build();
        employee = employeeRepository.save(employee);

        User user = User.builder()
                .employeeId(employee.getId())
                .email("jane.doe9002@example.com")
                .password("encoded_pass")
                .role("EMPLOYEE")
                .accountStatus("ACTIVE")
                .isActivated(true)
                .build();
        userRepository.save(user);
    }

    @Test
    @DisplayName("Lifecycle Dates: Verify automatic computation and zero-day buyout support")
    void testComputeLifecycleDates_ProbationAndBuyout() {
        // Verification of @PrePersist computed dates
        assertNotNull(employee.getProbationEndDate());
        assertEquals(employee.getProbationStartDate().plusMonths(3), employee.getProbationEndDate());
        assertTrue(employee.isProbationActive());

        // Zero-day buyout simulation (immediate same-day release)
        employee.setIsNoticePeriod(true);
        employee.setNoticeStartDate(LocalDate.now());
        employee.setNoticeDurationDays(0);
        employee.computeLifecycleDates();

        assertEquals(LocalDate.now(), employee.getNoticeEndDate());
        assertTrue(employee.isNoticePeriodActive());
    }

    @Test
    @DisplayName("Terminal State Filtering: Terminated and Inactive employees must not ghost as active/overdue")
    void testTerminalStateFiltering_NoGhosting() {
        Employee pastEmp = Employee.builder()
                .employeeCode("GHOST9003")
                .firstName("Ex")
                .lastName("Employee")
                .email("ex.emp@example.com")
                .department("HR")
                .designation("Recruiter")
                .joiningDate(LocalDate.now().minusYears(1))
                .status("TERMINATED")
                .isProbation(true)
                .probationStartDate(LocalDate.now().minusMonths(8))
                .probationDurationMonths(3)
                .probationEndDate(LocalDate.now().minusMonths(5))
                .isNoticePeriod(true)
                .noticeStartDate(LocalDate.now().minusMonths(2))
                .noticeDurationDays(30)
                .noticeEndDate(LocalDate.now().minusMonths(1))
                .build();

        // Terminal state guards must evaluate to false
        assertFalse(pastEmp.isProbationActive(), "Terminated employee cannot have active probation");
        assertFalse(pastEmp.isProbationOverdue(), "Terminated employee cannot be reported as overdue probation");
        assertFalse(pastEmp.isNoticePeriodActive(), "Terminated employee cannot have active notice period");
        assertFalse(pastEmp.isNoticePeriodOverdue(), "Terminated employee cannot be reported as overdue notice");
    }

    @Test
    @DisplayName("Confirm Probation: Sets probation to false, records note, and applies CTC salary revision")
    void testConfirmProbation_WithCtcRevision() {
        // Initial salary structure
        SalaryStructure initialStructure = SalaryStructure.builder()
                .employeeId(employee.getId())
                .basicPay(BigDecimal.valueOf(25000))
                .hra(BigDecimal.valueOf(10000))
                .specialAllowance(BigDecimal.valueOf(15000))
                .effectiveDate(LocalDate.now().minusMonths(2))
                .isActive(true)
                .build();
        salaryStructureRepository.save(initialStructure);

        ConfirmProbationRequest req = ConfirmProbationRequest.builder()
                .newGrossSalary(BigDecimal.valueOf(65000))
                .notes("Exceeded all Q3 engineering performance milestones")
                .build();

        EmployeeDetailDto updated = lifecycleService.confirmProbation(employee.getId(), req, "admin@example.com");

        assertFalse(updated.getIsProbation());
        assertEquals("ACTIVE", updated.getStatus());

        // Verify salary revision created
        SalaryStructure revised = salaryStructureRepository.findByEmployeeIdAndIsActiveTrue(employee.getId())
                .orElseThrow(() -> new AssertionError("Expected active salary structure"));
        assertEquals(0, BigDecimal.valueOf(65000).compareTo(revised.getTotalFixedGross()));
        assertEquals(0, BigDecimal.valueOf(32500.0).compareTo(revised.getBasicPay()));
        assertEquals(0, BigDecimal.valueOf(13000.0).compareTo(revised.getHra()));

        // Previous structure must be deactivated
        SalaryStructure old = salaryStructureRepository.findById(initialStructure.getId()).orElseThrow();
        assertFalse(old.getIsActive());
    }

    @Test
    @DisplayName("Extend Probation: Enforces 12-month statutory cap")
    void testExtendProbation_StatutoryCap() {
        // Already at 3 months, extend by 3 months -> total 6 months (Allowed)
        ExtendProbationRequest req1 = ExtendProbationRequest.builder()
                .extensionMonths(3)
                .reason("Requires additional time for project onboarding")
                .build();
        EmployeeDetailDto ext1 = lifecycleService.extendProbation(employee.getId(), req1, "admin@example.com");
        assertEquals(6, ext1.getProbationDurationMonths());

        // Attempting to extend beyond statutory 12-month cap (e.g. 7 more months -> 13)
        ExtendProbationRequest req2 = ExtendProbationRequest.builder()
                .extensionMonths(7)
                .reason("Over-extension attempt")
                .build();
        assertThrows(IllegalArgumentException.class, () ->
                lifecycleService.extendProbation(employee.getId(), req2, "admin@example.com")
        );
    }

    @Test
    @DisplayName("Initiate Resignation: Preserves probation history while entering notice period")
    void testInitiateResignation_PreservesProbationState() {
        // Jane is in probation (3 months)
        assertTrue(employee.getIsProbation());

        InitiateResignationRequest resignReq = InitiateResignationRequest.builder()
                .noticeStartDate(LocalDate.now())
                .noticeDurationDays(30)
                .reason("Accepted external job offer")
                .build();

        EmployeeDetailDto inNotice = lifecycleService.initiateResignation(
                employee.getId(),
                resignReq,
                "jane.doe9002@example.com"
        );

        assertTrue(inNotice.getIsNoticePeriod());
        assertEquals(30, inNotice.getNoticeDurationDays());
        // Probation state preserved in database for historical tenure accuracy
        Employee persisted = employeeRepository.findById(employee.getId()).orElseThrow();
        assertTrue(persisted.getIsProbation(), "Probation history must remain preserved");
    }

    @Test
    @DisplayName("Relieve Employee: Mandates reportee handover when manager is relieved, terminates account")
    void testRelieveEmployee_EnforcesManagerHandover() {
        // Manager has Jane Doe reporting to them
        assertEquals(1, employeeRepository.countByManagerId(manager.getId()));

        // 1. Relieving manager WITHOUT specifying replacement manager must fail
        RelieveEmployeeRequest invalidReq = RelieveEmployeeRequest.builder()
                .reason("Personal reasons")
                .build();
        assertThrows(IllegalStateException.class, () ->
                lifecycleService.relieveEmployee(manager.getId(), invalidReq, "hr@example.com")
        );

        // Create interim manager to accept the team
        Employee interimManager = Employee.builder()
                .employeeCode("MGR9009")
                .firstName("Interim")
                .lastName("Director")
                .email("interim.dir@example.com")
                .department("Engineering")
                .designation("Engineering Director")
                .joiningDate(LocalDate.now().minusYears(5))
                .status("ACTIVE")
                .build();
        interimManager = employeeRepository.save(interimManager);

        // 2. Relieving manager WITH replacement manager transfers Jane Doe seamlessly
        RelieveEmployeeRequest validReq = RelieveEmployeeRequest.builder()
                .reason("Moving overseas")
                .newManagerIdForReportees(interimManager.getId())
                .build();
        EmployeeDetailDto relievedManager = lifecycleService.relieveEmployee(manager.getId(), validReq, "hr@example.com");

        assertEquals("TERMINATED", relievedManager.getStatus());

        // Verify Jane's manager is now reassigned to the interim director
        Employee reloadedJane = employeeRepository.findById(employee.getId()).orElseThrow();
        assertNotNull(reloadedJane.getManager());
        assertEquals(interimManager.getId(), reloadedJane.getManager().getId());
    }

    @Test
    @DisplayName("Retract Resignation: Restores status and rejects retraction if past LWD")
    void testRetractResignation_Validation() {
        InitiateResignationRequest resignReq = InitiateResignationRequest.builder()
                .noticeStartDate(LocalDate.now())
                .noticeDurationDays(30)
                .reason("Offer")
                .build();
        lifecycleService.initiateResignation(employee.getId(), resignReq, "emp@example.com");

        RetractResignationRequest retractReq = RetractResignationRequest.builder()
                .reason("Counter-offer accepted with retention bonus")
                .build();

        EmployeeDetailDto retracted = lifecycleService.retractResignation(employee.getId(), retractReq, "hr@example.com");
        assertFalse(retracted.getIsNoticePeriod());
        assertNull(retracted.getNoticeStartDate());

        // Post-LWD past date check
        employee.setIsNoticePeriod(true);
        employee.setNoticeStartDate(LocalDate.now().minusDays(40));
        employee.setNoticeDurationDays(30);
        employee.setNoticeEndDate(LocalDate.now().minusDays(10));
        employeeRepository.save(employee);

        assertThrows(IllegalStateException.class, () ->
                lifecycleService.retractResignation(employee.getId(), retractReq, "hr@example.com")
        );
    }

    @Test
    @DisplayName("Leave Policy Rule: Restricts EL during probation and restricts non-LOP during notice")
    void testLifecycleLeavePolicyRule_Enforcement() {
        LeaveRequest elRequest = LeaveRequest.builder()
                .employeeId(employee.getId())
                .leaveType("EARNED")
                .startDate(LocalDate.now().plusDays(2))
                .endDate(LocalDate.now().plusDays(4))
                .build();

        // 1. Employee in probation cannot take Earned Leave
        IllegalArgumentException ex1 = assertThrows(IllegalArgumentException.class, () ->
                lifecycleLeavePolicyRule.validate(elRequest, employee)
        );
        assertTrue(ex1.getMessage().contains("Earned Leave cannot be availed during active probation"));

        // 2. Employee in notice period taking CASUAL leave without HR override
        employee.setIsProbation(false);
        employee.setIsNoticePeriod(true);
        employee.setNoticeStartDate(LocalDate.now());
        employee.setNoticeDurationDays(30);
        employee.setNoticeEndDate(LocalDate.now().plusDays(30));

        LeaveRequest casualRequest = LeaveRequest.builder()
                .employeeId(employee.getId())
                .leaveType("CASUAL")
                .startDate(LocalDate.now().plusDays(5))
                .endDate(LocalDate.now().plusDays(6))
                .build();

        IllegalArgumentException ex2 = assertThrows(IllegalArgumentException.class, () ->
                lifecycleLeavePolicyRule.validate(casualRequest, employee)
        );
        assertTrue(ex2.getMessage().contains("Regular leaves (Casual, Sick, Earned) are locked during notice period"));

        // 3. Loss Of Pay / Unpaid leave during notice period is permitted
        LeaveRequest lopRequest = LeaveRequest.builder()
                .employeeId(employee.getId())
                .leaveType("LOP")
                .startDate(LocalDate.now().plusDays(5))
                .endDate(LocalDate.now().plusDays(6))
                .build();

        assertDoesNotThrow(() -> lifecycleLeavePolicyRule.validate(lopRequest, employee));
    }

    @Test
    @DisplayName("Regression: Probation confirm unlocks EL quota, notice extend syncs relievingDate, retract preserves PROBATION")
    void testProbationConfirmUnlocksElAndNoticeExtendAndRetractPreservesProbation() {
        employee.setIsProbation(true);
        employee.setStatus("PROBATION");
        employeeRepository.save(employee);

        // 1. Initiate & retract resignation while still on probation -> must restore PROBATION, not ACTIVE
        lifecycleService.initiateResignation(employee.getId(),
                InitiateResignationRequest.builder().noticeDurationDays(30).build(), "hr@company.com");
        EmployeeDetailDto retracted = lifecycleService.retractResignation(employee.getId(),
                RetractResignationRequest.builder().reason("Changed mind").build(), "hr@company.com");
        assertEquals("PROBATION", retracted.getStatus());

        // 2. Extend notice -> must advance relievingDate along with noticeEndDate
        lifecycleService.initiateResignation(employee.getId(),
                InitiateResignationRequest.builder().noticeStartDate(LocalDate.now()).noticeDurationDays(30).build(), "hr@company.com");
        LocalDate extendedEnd = LocalDate.now().plusDays(45);
        lifecycleService.extendNotice(employee.getId(),
                ExtendNoticeRequest.builder().extensionDays(15).newEndDate(extendedEnd).build(), "hr@company.com");
        Employee updatedEmp = employeeRepository.findById(employee.getId()).orElseThrow();
        assertEquals(extendedEnd, updatedEmp.getNoticeEndDate());
        assertEquals(extendedEnd, updatedEmp.getRelievingDate());

        // 3. Confirm probation on another probationer with EL balance=0 -> must unlock EL quota
        Employee probEmp = employeeRepository.save(Employee.builder()
                .employeeCode("PROB-EL-01")
                .firstName("Prob")
                .lastName("Tester")
                .email("prob.el.unlock@example.com")
                .department("Engineering")
                .joiningDate(LocalDate.now().minusYears(1))
                .isProbation(true)
                .status("PROBATION")
                .build());
        leaveBalanceRepository.save(com.example.hr_management_backend.features.leaves.model.LeaveBalance.builder()
                .employeeId(probEmp.getId())
                .year(LocalDate.now().getYear())
                .casualLeaveQuota(6.0)
                .sickLeaveQuota(6.0)
                .earnedLeaveQuota(0.0)
                .build());
        lifecycleService.confirmProbation(probEmp.getId(), new ConfirmProbationRequest(), "hr@company.com");
        Employee confirmed = employeeRepository.findById(probEmp.getId()).orElseThrow();
        assertFalse(Boolean.TRUE.equals(confirmed.getIsProbation()));
        assertEquals("ACTIVE", confirmed.getStatus());
        var unlockedBalance = leaveBalanceRepository.findByEmployeeIdAndYear(probEmp.getId(), LocalDate.now().getYear()).orElseThrow();
        assertEquals(6.0, unlockedBalance.getEarnedLeaveQuota());
    }
}

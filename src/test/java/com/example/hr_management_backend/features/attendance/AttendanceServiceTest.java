package com.example.hr_management_backend.features.attendance;

import com.example.hr_management_backend.features.attendance.controller.AttendanceController;
import com.example.hr_management_backend.features.attendance.dto.AttendanceCalendarDayDto;
import com.example.hr_management_backend.features.attendance.dto.BiometricImportSummaryDto;
import com.example.hr_management_backend.features.attendance.model.Attendance;
import com.example.hr_management_backend.features.attendance.repository.AttendanceRepository;
import com.example.hr_management_backend.features.attendance.service.AttendanceService;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.leaves.controller.LeaveController;
import com.example.hr_management_backend.features.leaves.model.LeaveRequest;
import com.example.hr_management_backend.features.leaves.repository.LeaveRequestRepository;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
public class AttendanceServiceTest {

    @Autowired
    private AttendanceService attendanceService;

    @Autowired
    private AttendanceRepository attendanceRepository;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private LeaveRequestRepository leaveRequestRepository;

    private Employee testEmployee;

    @BeforeEach
    void setUp() {
        testEmployee = employeeRepository.save(Employee.builder()
                .firstName("Karan")
                .lastName("Kapoor")
                .email("karan.attendance." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-ATT-01")
                .department("Engineering")
                .designation("Software Engineer")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .build());
    }

    @Test
    @DisplayName("Test 1: Check-in records first punch and preserves it on subsequent punches (Rule 2)")
    void testCheckInNonDestructive() {
        LocalTime firstPunch = LocalTime.of(9, 30);
        Attendance att1 = attendanceService.checkIn(testEmployee.getId(), firstPunch);
        assertNotNull(att1.getId());
        assertEquals(firstPunch, att1.getCheckInTime());
        assertEquals("PRESENT", att1.getStatus());

        // Subsequent check-in at 10:45 AM must preserve the original 9:30 AM check-in
        LocalTime secondPunch = LocalTime.of(10, 45);
        Attendance att2 = attendanceService.checkIn(testEmployee.getId(), secondPunch);
        assertEquals(att1.getId(), att2.getId());
        assertEquals(firstPunch, att2.getCheckInTime(), "Original check-in time must never be overwritten");
    }

    @Test
    @DisplayName("Test 2: Late arrival punch after grace cutoff classified as LATE (Rule 3 & 4)")
    void testCheckInLateArrival() {
        // Universal shift start is 10:00 with 15-min grace -> late cutoff is 10:15
        LocalTime latePunch = LocalTime.of(10, 25);
        Attendance att = attendanceService.checkIn(testEmployee.getId(), latePunch);
        assertEquals("LATE", att.getStatus());
    }

    @Test
    @DisplayName("Test 3: Late arrival punch waived by approved LATE_ARRIVAL leave (Rule 4 & 6)")
    void testCheckInWithApprovedLateWaiver() {
        LocalDate today = LocalDate.now();
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("LATE_ARRIVAL")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(10, 0))
                .endTime(LocalTime.of(11, 0))
                .totalDays(0.0)
                .status("APPROVED")
                .build());

        // Check-in at 10:30 AM (before waiver expires at 11:00 AM)
        LocalTime punch = LocalTime.of(10, 30);
        Attendance att = attendanceService.checkIn(testEmployee.getId(), punch);
        assertEquals("PRESENT", att.getStatus(), "Approved late waiver must maintain PRESENT status");
    }

    @Test
    @DisplayName("Test 4: Check-in blocked when employee is on approved full-day leave (Rule 6)")
    void testCheckInBlockedOnApprovedLeave() {
        LocalDate today = LocalDate.now();
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("CASUAL")
                .startDate(today)
                .endDate(today)
                .totalDays(1.0)
                .status("APPROVED")
                .build());

        assertThrows(IllegalStateException.class, () ->
                attendanceService.checkIn(testEmployee.getId(), LocalTime.of(9, 30)));
    }

    @Test
    @DisplayName("Test 5: Check-out under 4 hours (240 mins) duration classified as HALF_DAY (Rule 5)")
    void testCheckOutUnderFourHoursMarkedHalfDay() {
        // Check-in at 10:00 AM
        attendanceService.checkIn(testEmployee.getId(), LocalTime.of(10, 0));

        // Check-out at 1:00 PM (180 mins < 240 mins)
        Attendance outAtt = attendanceService.checkOut(testEmployee.getId(), LocalTime.of(13, 0));
        assertEquals(180, outAtt.getTotalWorkingMinutes());
        assertEquals("HALF_DAY", outAtt.getStatus(), "Working under 240 mins must be classified as HALF_DAY");
    }

    @Test
    @DisplayName("Test 6: Check-out standard full day duration >= 8 hours (Rule 5)")
    void testCheckOutStandardFullDay() {
        // Check-in at 9:30 AM
        attendanceService.checkIn(testEmployee.getId(), LocalTime.of(9, 30));

        // Check-out at 19:00 PM (570 mins)
        Attendance outAtt = attendanceService.checkOut(testEmployee.getId(), LocalTime.of(19, 0));
        assertEquals(570, outAtt.getTotalWorkingMinutes());
        assertEquals("PRESENT", outAtt.getStatus());
    }

    @Test
    @DisplayName("Test 7: Check-out before check-in throws IllegalStateException (Rule 2)")
    void testCheckOutWithoutCheckInThrows() {
        assertThrows(IllegalStateException.class, () ->
                attendanceService.checkOut(testEmployee.getId(), LocalTime.of(19, 0)));
    }

    @Test
    @DisplayName("Test 8: Monthly calendar summary marks weekends and leaves properly (Rule 11)")
    void testMonthlyCalendarSummary() {
        // October 2026 calendar summary
        List<AttendanceCalendarDayDto> days = attendanceService.getMonthlyCalendarSummary(testEmployee.getId(), 2026, 10);
        assertNotNull(days);
        assertEquals(31, days.size());

        // Verify Sundays are marked WEEKEND
        AttendanceCalendarDayDto sunday = days.stream()
                .filter(d -> d.getDate().getDayOfWeek() == java.time.DayOfWeek.SUNDAY)
                .findFirst()
                .orElseThrow();
        assertEquals("WEEKEND", sunday.getStatus());

        // Verify Saturdays are marked WEEKEND
        AttendanceCalendarDayDto saturday = days.stream()
                .filter(d -> d.getDate().getDayOfWeek() == java.time.DayOfWeek.SATURDAY)
                .findFirst()
                .orElseThrow();
        assertEquals("WEEKEND", saturday.getStatus());
    }

    @Test
    @DisplayName("Test 9: Pure JVM Biometric Excel Import with Multi-Row Deduplication (Rule 7, 8, 9)")
    void testBiometricExcelImportAndDeduplication() throws Exception {
        LocalDate importDate = LocalDate.of(2026, 10, 15);

        // Build an in-memory Excel workbook with 2 rows for Karan Kapoor (simulating split/repeated punches)
        byte[] excelBytes;
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Punches");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("S.No");
            header.createCell(1).setCellValue("Employee Name");
            header.createCell(2).setCellValue("In 1");
            header.createCell(3).setCellValue("Out 1");

            // Row 1: Karan Kapoor morning punch
            Row row1 = sheet.createRow(1);
            row1.createCell(0).setCellValue(1);
            row1.createCell(1).setCellValue(testEmployee.getFirstName() + " " + testEmployee.getLastName());
            row1.createCell(2).setCellValue("09:30 AM");
            row1.createCell(3).setCellValue("01:00 PM");

            // Row 2: Karan Kapoor afternoon punch (duplicate entry in raw machine dump)
            Row row2 = sheet.createRow(2);
            row2.createCell(0).setCellValue(2);
            row2.createCell(1).setCellValue(testEmployee.getFirstName() + " " + testEmployee.getLastName());
            row2.createCell(2).setCellValue("02:00 PM");
            row2.createCell(3).setCellValue("07:00 PM");

            wb.write(bos);
            excelBytes = bos.toByteArray();
        }

        MockMultipartFile file = new MockMultipartFile("file", "biometric_sample.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", excelBytes);

        BiometricImportSummaryDto summary = attendanceService.parseAndCommitBiometricExcel(file, importDate);
        assertNotNull(summary);

        // Must successfully deduplicate: only 1 attendance record in DB for Karan Kapoor on Oct 15
        List<Attendance> records = attendanceRepository.findByEmployeeIdAndDateBetween(testEmployee.getId(), importDate, importDate);
        assertEquals(1, records.size(), "Deduplication must result in exactly 1 attendance record per employee per day");

        Attendance saved = records.get(0);
        assertEquals(LocalTime.of(9, 30), saved.getCheckInTime(), "Earliest punch must be captured as firstIn");
        assertEquals(LocalTime.of(19, 0), saved.getCheckOutTime(), "Latest punch must be captured as lastOut");
        assertEquals("PRESENT", saved.getStatus());
    }

    @Test
    @DisplayName("Test 10: Database Unique Constraint Enforces 1 Record Per Day (Rule 1)")
    void testUniqueConstraintEnforcement() {
        LocalDate date = LocalDate.of(2026, 10, 12);
        attendanceRepository.saveAndFlush(new Attendance(null, testEmployee.getId(), date, LocalTime.of(9, 0), LocalTime.of(18, 0), "PRESENT"));

        // Inserting a second record with identical employeeId and date must throw DataIntegrityViolationException
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> {
            attendanceRepository.saveAndFlush(new Attendance(null, testEmployee.getId(), date, LocalTime.of(10, 0), LocalTime.of(19, 0), "LATE"));
        });
    }

    @Test
    @DisplayName("Test 11: Mid-Month Hire Pre-Joining Days Marked PRE_JOINING Without LOP / Unexcused Absences")
    void testPreJoiningDaysAreNotMarkedAsLopOrAbsent() {
        LocalDate joiningDate = LocalDate.of(2026, 10, 15);
        Employee midMonthEmployee = employeeRepository.save(Employee.builder()
                .firstName("Aarav")
                .lastName("Mehta")
                .email("aarav.joining." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-JOIN-01")
                .department("Engineering")
                .designation("DevOps Engineer")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .joiningDate(joiningDate)
                .build());

        List<AttendanceCalendarDayDto> calendar = attendanceService.getMonthlyCalendarSummary(midMonthEmployee.getId(), 2026, 10);
        assertNotNull(calendar);
        assertEquals(31, calendar.size());

        // Days 1 through 14 must be PRE_JOINING, NOT UNEXCUSED_ABSENT or LOP_LEAVE
        for (int day = 1; day <= 14; day++) {
            LocalDate d = LocalDate.of(2026, 10, day);
            AttendanceCalendarDayDto dayDto = calendar.stream()
                    .filter(c -> c.getDate().equals(d))
                    .findFirst()
                    .orElseThrow();
            assertEquals("PRE_JOINING", dayDto.getStatus(), "Day " + day + " prior to joining date must be PRE_JOINING");
            assertEquals("Pre-Joining", dayDto.getStatusLabel());
        }

        // On or after joining date (Oct 15), if no punch and in past, it is not PRE_JOINING
        AttendanceCalendarDayDto joinDayDto = calendar.stream()
                .filter(c -> c.getDate().equals(joiningDate))
                .findFirst()
                .orElseThrow();
        assertNotEquals("PRE_JOINING", joinDayDto.getStatus(), "Joining date must not be PRE_JOINING");
    }

    @Test
    @DisplayName("Regression: Half-day Session 1 & Session 2 punches retain HALF_DAY_LEAVE; partial cancellation keeps remaining leave")
    void testHalfDaySessionPunchesAndMultipleLeaveCancellation() {
        LocalDate today = LocalDate.now();

        // Session 1 approved half-day leave -> afternoon punch in at 15:05 and out at 19:00 must keep HALF_DAY_LEAVE (not LATE/HALF_DAY)
        LeaveRequest morningOff = leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("CASUAL")
                .startDate(today)
                .endDate(today)
                .startSession("Session 1")
                .endSession("Session 1")
                .totalDays(0.5)
                .status("APPROVED")
                .build());

        Attendance checkedIn = attendanceService.checkIn(testEmployee.getId(), LocalTime.of(15, 5));
        assertEquals("HALF_DAY_LEAVE", checkedIn.getStatus());

        Attendance checkedOut = attendanceService.checkOut(testEmployee.getId(), LocalTime.of(19, 0));
        assertEquals("HALF_DAY_LEAVE", checkedOut.getStatus());

        // Session 2 approved half-day leave -> morning punch 10:05..14:00 must keep HALF_DAY_LEAVE (not LATE)
        Employee emp2 = employeeRepository.save(Employee.builder()
                .firstName("Half")
                .lastName("SessionTwo")
                .email("half.s2." + UUID.randomUUID() + "@company.com")
                .department("Engineering")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .build());
        LeaveRequest afternoonOff = leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(emp2.getId())
                .leaveType("SICK")
                .startDate(today)
                .endDate(today)
                .startSession("Session 2")
                .endSession("Session 2")
                .totalDays(0.5)
                .status("APPROVED")
                .build());

        attendanceService.checkIn(emp2.getId(), LocalTime.of(10, 5));
        Attendance out2 = attendanceService.checkOut(emp2.getId(), LocalTime.of(14, 0));
        assertEquals("HALF_DAY_LEAVE", out2.getStatus());

        // Partial cancellation when 2 leaves overlap same date keeps remaining leave on attendance
        attendanceService.syncLeaveToAttendance(testEmployee.getId(), today, today, 0.5, "CASUAL");
        // Cancel morningOff in DB, leave only afternoon copy on a different employee or confirm removal preserves another approved leave
        morningOff.setStatus("CANCELLED");
        leaveRequestRepository.save(morningOff);
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("WORK_FROM_HOME")
                .startDate(today)
                .endDate(today)
                .totalDays(1.0)
                .status("APPROVED")
                .build());
        attendanceService.removeLeaveFromAttendance(testEmployee.getId(), today, today);
        Attendance afterRemove = attendanceRepository.findByEmployeeIdAndDate(testEmployee.getId(), today).orElseThrow();
        assertEquals("PRESENT (WFH)", afterRemove.getStatus());
        assertNotNull(afternoonOff.getId());
    }

    @Test
    @DisplayName("Regression: Multiple same-day short breaks and chained late/break permissions both waive penalties cleanly")
    void testMultipleSameDayAndChainedTimePermissionsWaiveLateAndEarlyOut() {
        LocalDate today = LocalDate.now();

        // Scenario A: Two SHORT_BREAKs same day (morning 10:00-11:00 and evening 18:00-19:00)
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(10, 0))
                .endTime(LocalTime.of(11, 0))
                .isTimeBased(true)
                .status("APPROVED")
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(18, 0))
                .endTime(LocalTime.of(19, 0))
                .isTimeBased(true)
                .status("APPROVED")
                .build());

        Attendance in1 = attendanceService.checkIn(testEmployee.getId(), LocalTime.of(10, 50));
        assertEquals("PRESENT", in1.getStatus());
        Attendance out1 = attendanceService.checkOut(testEmployee.getId(), LocalTime.of(18, 5));
        assertEquals("PRESENT", out1.getStatus());

        // Scenario B: Chained LATE_ARRIVAL (10:00-11:00) + SHORT_BREAK (11:00-12:00) waives 11:45 AM check-in
        Employee empChained = employeeRepository.save(Employee.builder()
                .firstName("Chain")
                .lastName("Perms")
                .email("chain.perms." + UUID.randomUUID() + "@company.com")
                .department("Engineering")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(empChained.getId())
                .leaveType("LATE_ARRIVAL")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(10, 0))
                .endTime(LocalTime.of(11, 0))
                .isTimeBased(true)
                .status("APPROVED")
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(empChained.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(11, 0))
                .endTime(LocalTime.of(12, 0))
                .isTimeBased(true)
                .status("APPROVED")
                .build());

        Attendance in2 = attendanceService.checkIn(empChained.getId(), LocalTime.of(11, 45));
        assertEquals("PRESENT", in2.getStatus());
        Attendance out2 = attendanceService.checkOut(empChained.getId(), LocalTime.of(19, 0));
        assertEquals("PRESENT", out2.getStatus());
    }

    private MockMultipartFile buildBiometricWorkbook(String empFullName, String inTime, String outTime) throws Exception {
        byte[] excelBytes;
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Punches");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("S.No");
            header.createCell(1).setCellValue("Employee Name");
            header.createCell(2).setCellValue("In 1");
            header.createCell(3).setCellValue("Out 1");

            Row row1 = sheet.createRow(1);
            row1.createCell(0).setCellValue(1);
            row1.createCell(1).setCellValue(empFullName);
            row1.createCell(2).setCellValue(inTime);
            row1.createCell(3).setCellValue(outTime);

            wb.write(bos);
            excelBytes = bos.toByteArray();
        }
        return new MockMultipartFile("file", "biometric_case.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", excelBytes);
    }

    @Test
    @DisplayName("Standing lateArrivalAllowedUntil (10:30) + SHORT_BREAK (10:30-12:30): 12:30 PRESENT, 12:31 LATE")
    void testStandingLatePrePermissionChainsWithShortBreakExactBoundary() {
        LocalDate today = LocalDate.now();
        Employee empBoundaryOk = employeeRepository.save(Employee.builder()
                .firstName("Riya")
                .lastName("Sharma")
                .email("riya.ok." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-PRE-01")
                .department("Engineering")
                .designation("Developer")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .lateArrivalAllowedUntil(LocalTime.of(10, 30))
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(empBoundaryOk.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(10, 30))
                .endTime(LocalTime.of(12, 30))
                .status("APPROVED")
                .build());

        Attendance at1230 = attendanceService.checkIn(empBoundaryOk.getId(), LocalTime.of(12, 30));
        assertEquals("PRESENT", at1230.getStatus(), "12:30 arrival after 10:30 pre-perm + 10:30-12:30 short break must be PRESENT");
        Attendance outOk = attendanceService.checkOut(empBoundaryOk.getId(), LocalTime.of(19, 0));
        assertEquals("PRESENT", outOk.getStatus());

        Employee empOneMinLate = employeeRepository.save(Employee.builder()
                .firstName("RiyaLate")
                .lastName("Sharma")
                .email("riya.late." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-PRE-02")
                .department("Engineering")
                .designation("Developer")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .lateArrivalAllowedUntil(LocalTime.of(10, 30))
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(empOneMinLate.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(10, 30))
                .endTime(LocalTime.of(12, 30))
                .status("APPROVED")
                .build());

        Attendance at1231 = attendanceService.checkIn(empOneMinLate.getId(), LocalTime.of(12, 31));
        assertEquals("LATE", at1231.getStatus(), "12:31 arrival exceeds chained cutoff 12:30 and must be LATE");
    }

    @Test
    @DisplayName("Standing earlyOutAllowedAfter (17:30) + SHORT_BREAK (15:30-17:30): 15:30 PRESENT, 15:29 LATE")
    void testStandingEarlyOutPrePermissionChainsWithShortBreakExactBoundary() {
        LocalDate today = LocalDate.now();
        Employee empOk = employeeRepository.save(Employee.builder()
                .firstName("Dev")
                .lastName("Patel")
                .email("dev.ok." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-EO-01")
                .department("Engineering")
                .designation("QA")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .earlyOutAllowedAfter(LocalTime.of(17, 30))
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(empOk.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(15, 30))
                .endTime(LocalTime.of(17, 30))
                .status("APPROVED")
                .build());

        attendanceService.checkIn(empOk.getId(), LocalTime.of(10, 0));
        Attendance out1530 = attendanceService.checkOut(empOk.getId(), LocalTime.of(15, 30));
        assertEquals("PRESENT", out1530.getStatus(), "15:30 check-out with 17:30 pre-perm + 15:30-17:30 short break must be PRESENT");

        Employee empEarly = employeeRepository.save(Employee.builder()
                .firstName("DevEarly")
                .lastName("Patel")
                .email("dev.early." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-EO-02")
                .department("Engineering")
                .designation("QA")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .earlyOutAllowedAfter(LocalTime.of(17, 30))
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(empEarly.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(15, 30))
                .endTime(LocalTime.of(17, 30))
                .status("APPROVED")
                .build());

        attendanceService.checkIn(empEarly.getId(), LocalTime.of(10, 0));
        Attendance out1529 = attendanceService.checkOut(empEarly.getId(), LocalTime.of(15, 29));
        assertEquals("LATE", out1529.getStatus(), "15:29 check-out precedes chained early cutoff 15:30 and must be LATE");
    }

    @Test
    @DisplayName("Standing late pre-permission + EARLY_OUT (17:00-19:00) + SHORT_BREAK (16:00-17:00) + reEvaluateAttendance")
    void testEarlyOutApplicationAndPrePermissionChainingAndReEvaluate() {
        LocalDate today = LocalDate.now();
        Employee empChain = employeeRepository.save(Employee.builder()
                .firstName("Meera")
                .lastName("Nair")
                .email("meera." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-EO-03")
                .department("Product")
                .designation("PM")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .lateArrivalAllowedUntil(LocalTime.of(10, 30))
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(empChain.getId())
                .leaveType("EARLY_OUT")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(17, 0))
                .endTime(LocalTime.of(19, 0))
                .status("APPROVED")
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(empChain.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(16, 0))
                .endTime(LocalTime.of(17, 0))
                .status("APPROVED")
                .build());

        attendanceService.checkIn(empChain.getId(), LocalTime.of(10, 30));
        Attendance out1600 = attendanceService.checkOut(empChain.getId(), LocalTime.of(16, 0));
        assertEquals("PRESENT", out1600.getStatus(), "Chained EARLY_OUT (17:00) + SHORT_BREAK (16:00-17:00) must allow 16:00 check-out");

        // Standing earlyOutAllowedAfter alone + retroactive reEvaluateAttendance
        Employee empStandingEarly = employeeRepository.save(Employee.builder()
                .firstName("Nikhil")
                .lastName("Roy")
                .email("nikhil." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-EO-04")
                .department("Product")
                .designation("Analyst")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .earlyOutAllowedAfter(LocalTime.of(17, 30))
                .build());
        attendanceRepository.saveAndFlush(new Attendance(null, empStandingEarly.getId(), today,
                LocalTime.of(10, 0), LocalTime.of(18, 0), "LATE"));
        attendanceService.reEvaluateAttendance(empStandingEarly.getId(), today);
        Attendance updated = attendanceRepository.findByEmployeeIdAndDate(empStandingEarly.getId(), today).orElseThrow();
        assertEquals("PRESENT", updated.getStatus(), "reEvaluateAttendance must honor Employee.earlyOutAllowedAfter=17:30");
    }

    @Test
    @DisplayName("Session 1 half-day + afternoon SHORT_BREAK (15:00-16:00) chains onto 15:15 cutoff")
    void testSessionOneHalfDayPlusAfternoonShortBreak() {
        LocalDate today = LocalDate.now();
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("CASUAL")
                .startDate(today)
                .endDate(today)
                .startSession("Session 1")
                .endSession("Session 1")
                .totalDays(0.5)
                .status("APPROVED")
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(15, 0))
                .endTime(LocalTime.of(16, 0))
                .status("APPROVED")
                .build());

        Attendance in = attendanceService.checkIn(testEmployee.getId(), LocalTime.of(15, 50));
        assertEquals("HALF_DAY_LEAVE", in.getStatus(), "15:50 check-in with Session 1 half-day + 15:00-16:00 SHORT_BREAK must keep HALF_DAY_LEAVE");
        Attendance out = attendanceService.checkOut(testEmployee.getId(), LocalTime.of(19, 0));
        assertEquals("HALF_DAY_LEAVE", out.getStatus());
    }

    @Test
    @DisplayName("Biometric Excel: Approved WORK_FROM_HOME with 0 punches is PRESENT (WFH), not UNEXCUSED_ABSENT")
    void testBiometricZeroPunchWfhMarkedPresentWfh() throws Exception {
        LocalDate targetDate = LocalDate.now().minusDays(2);
        String fullName = testEmployee.getFirstName() + " " + testEmployee.getLastName();
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("WORK_FROM_HOME")
                .startDate(targetDate)
                .endDate(targetDate)
                .status("APPROVED")
                .build());

        MockMultipartFile file = buildBiometricWorkbook(fullName, "-", "-");
        BiometricImportSummaryDto summary = attendanceService.parseAndCommitBiometricExcel(file, targetDate);

        assertEquals(0, summary.getAbsentCount(), "Approved WFH employee with 0 punches must not be counted absent");
        assertEquals(1, summary.getPresentCount(), "Approved WFH employee with 0 punches must count as present");
        Attendance saved = attendanceRepository.findByEmployeeIdAndDate(testEmployee.getId(), targetDate).orElseThrow();
        assertEquals("PRESENT (WFH)", saved.getStatus());
    }

    @Test
    @DisplayName("Biometric Excel: Standing pre-perm + SHORT_BREAK + overnight punch + idempotent re-import + leave cleanup")
    void testBiometricPermissionsOvernightIdempotencyAndLeaveCleanup() throws Exception {
        LocalDate targetDate = LocalDate.now().minusDays(3);
        Employee empBio = employeeRepository.save(Employee.builder()
                .firstName("Sana")
                .lastName("Verma")
                .email("sana." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-BIO-01")
                .department("Ops")
                .designation("Lead")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .lateArrivalAllowedUntil(LocalTime.of(10, 30))
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(empBio.getId())
                .leaveType("SHORT_BREAK")
                .startDate(targetDate)
                .endDate(targetDate)
                .startTime(LocalTime.of(10, 30))
                .endTime(LocalTime.of(12, 30))
                .status("APPROVED")
                .build());

        // 12:30 PM arrival with 10:30 standing permission + 10:30-12:30 SHORT_BREAK -> PRESENT
        String fullName = empBio.getFirstName() + " " + empBio.getLastName();
        MockMultipartFile okFile = buildBiometricWorkbook(fullName, "12:30 PM", "07:00 PM");
        attendanceService.parseAndCommitBiometricExcel(okFile, targetDate);
        Attendance savedOk = attendanceRepository.findByEmployeeIdAndDate(empBio.getId(), targetDate).orElseThrow();
        assertEquals("PRESENT", savedOk.getStatus());

        // Re-import on same date at 12:31 PM updates idempotently to LATE (no duplicate key error)
        MockMultipartFile lateFile = buildBiometricWorkbook(fullName, "12:31 PM", "07:00 PM");
        attendanceService.parseAndCommitBiometricExcel(lateFile, targetDate);
        Attendance savedLate = attendanceRepository.findByEmployeeIdAndDate(empBio.getId(), targetDate).orElseThrow();
        assertEquals("LATE", savedLate.getStatus());

        // Overnight shift (22:00 -> 06:00 next day = 480 mins) with lateArrivalAllowedUntil covering 22:00 check duration calc
        Employee empNight = employeeRepository.save(Employee.builder()
                .firstName("Kabir")
                .lastName("Night")
                .email("kabir." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-BIO-02")
                .department("Ops")
                .designation("SRE")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .lateArrivalAllowedUntil(LocalTime.of(22, 30))
                .build());
        MockMultipartFile nightFile = buildBiometricWorkbook(empNight.getFirstName() + " " + empNight.getLastName(), "10:00 PM", "06:00 AM");
        attendanceService.parseAndCommitBiometricExcel(nightFile, targetDate);
        Attendance nightAtt = attendanceRepository.findByEmployeeIdAndDate(empNight.getId(), targetDate).orElseThrow();
        assertEquals("PRESENT", nightAtt.getStatus(), "Overnight 22:00-06:00 (480 mins) must not trigger <240 min HALF_DAY");

        // removeLeaveFromAttendance deletes biometric PAID_LEAVE/LOP_LEAVE rows when leave is cancelled
        LocalDate lopDate = targetDate.minusDays(1);
        LeaveRequest lopLeave = leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(empBio.getId())
                .leaveType("LOP")
                .startDate(lopDate)
                .endDate(lopDate)
                .status("APPROVED")
                .build());
        attendanceRepository.saveAndFlush(new Attendance(null, empBio.getId(), lopDate, null, null, "LOP_LEAVE"));
        leaveRequestRepository.delete(lopLeave);
        attendanceService.removeLeaveFromAttendance(empBio.getId(), lopDate, lopDate);
        assertTrue(attendanceRepository.findByEmployeeIdAndDate(empBio.getId(), lopDate).isEmpty(),
                "removeLeaveFromAttendance must delete biometric LOP_LEAVE/PAID_LEAVE placeholders");
    }

    @Test
    @DisplayName("Monthly Calendar: Exempt employee shows EXEMPT and LOP leave shows LOP_LEAVE")
    void testCalendarExemptAndLopStatus() {
        Employee exemptEmp = employeeRepository.save(Employee.builder()
                .firstName("Director")
                .lastName("Exempt")
                .email("director." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-EX-01")
                .department("Executive")
                .designation("Director")
                .role("ADMIN")
                .isAttendanceTracked(false)
                .build());

        List<AttendanceCalendarDayDto> exemptCal = attendanceService.getMonthlyCalendarSummary(exemptEmp.getId(), 2026, 10);
        AttendanceCalendarDayDto wedDay = exemptCal.stream()
                .filter(d -> d.getDate().equals(LocalDate.of(2026, 10, 14)))
                .findFirst().orElseThrow();
        assertEquals("EXEMPT", wedDay.getStatus());

        LocalDate lopDay = LocalDate.of(2026, 10, 14);
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("LOP")
                .startDate(lopDay)
                .endDate(lopDay)
                .status("APPROVED")
                .build());
        List<AttendanceCalendarDayDto> empCal = attendanceService.getMonthlyCalendarSummary(testEmployee.getId(), 2026, 10);
        AttendanceCalendarDayDto lopDto = empCal.stream()
                .filter(d -> d.getDate().equals(lopDay))
                .findFirst().orElseThrow();
        assertEquals("LOP_LEAVE", lopDto.getStatus());
    }

    @Test
    @DisplayName("Clear Data Endpoints: Blocked in prod profile, allowed in non-prod/debug profile")
    void testClearDataEndpointsBlockedInProdAllowedInDebug() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        AttendanceController prodAttController = new AttendanceController(attendanceService, null, prodEnv);
        LeaveController prodLeaveController = new LeaveController(null, null, prodEnv);

        assertThrows(AccessDeniedException.class, prodAttController::clearAllAttendance);
        assertThrows(AccessDeniedException.class, prodLeaveController::clearAllLeaveData);
        assertThrows(AccessDeniedException.class, () -> prodLeaveController.clearEmployeeLeaveData(testEmployee.getId()));

        MockEnvironment devEnv = new MockEnvironment();
        devEnv.setActiveProfiles("dev");
        AttendanceController devAttController = new AttendanceController(attendanceService, null, devEnv);
        attendanceService.checkIn(testEmployee.getId(), LocalTime.of(9, 45));
        assertTrue(attendanceRepository.findByEmployeeIdAndDate(testEmployee.getId(), LocalDate.now()).isPresent());
        devAttController.clearAllAttendance();
        assertTrue(attendanceRepository.findByEmployeeIdAndDate(testEmployee.getId(), LocalDate.now()).isEmpty());
    }

    @Test
    @DisplayName("Case 31: Re-checkout recovers from accidental early HALF_DAY when arrival on-time, but preserves LATE check-in")
    void testReCheckoutRecoversAccidentalHalfDayAndPreservesLateCheckIn() {
        Attendance inOk = attendanceService.checkIn(testEmployee.getId(), LocalTime.of(9, 50));
        assertEquals("PRESENT", inOk.getStatus());

        Attendance accidentalEarlyOut = attendanceService.checkOut(testEmployee.getId(), LocalTime.of(11, 0));
        assertEquals("HALF_DAY", accidentalEarlyOut.getStatus());

        Attendance correctedOut = attendanceService.checkOut(testEmployee.getId(), LocalTime.of(19, 0));
        assertEquals("PRESENT", correctedOut.getStatus(), "Corrected full-day checkout must recover from accidental HALF_DAY");
        assertEquals(550, correctedOut.getTotalWorkingMinutes());

        Employee lateEmp = employeeRepository.save(Employee.builder()
                .firstName("LateReOut")
                .lastName("User")
                .email("latereout." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-31-LATE")
                .department("Engineering")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .build());
        attendanceService.checkIn(lateEmp.getId(), LocalTime.of(11, 0));
        assertEquals("HALF_DAY", attendanceService.checkOut(lateEmp.getId(), LocalTime.of(12, 0)).getStatus());
        Attendance lateFinalOut = attendanceService.checkOut(lateEmp.getId(), LocalTime.of(19, 30));
        assertEquals("LATE", lateFinalOut.getStatus(), "Late check-in must remain LATE after corrected evening check-out");
    }

    @Test
    @DisplayName("Case 32: Cancelling afternoon SHORT_BREAK on a Session 1 half-day triggers reEvaluateAttendance to LATE")
    void testPartialCancelShortBreakOnHalfDayTriggersReEvaluation() {
        LocalDate today = LocalDate.now();
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("CASUAL")
                .startDate(today)
                .endDate(today)
                .startSession("Session 1")
                .endSession("Session 1")
                .totalDays(0.5)
                .status("APPROVED")
                .build());
        LeaveRequest shortBreak = leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(15, 0))
                .endTime(LocalTime.of(16, 0))
                .status("APPROVED")
                .build());

        attendanceService.checkIn(testEmployee.getId(), LocalTime.of(15, 50));
        Attendance outBeforeCancel = attendanceService.checkOut(testEmployee.getId(), LocalTime.of(19, 0));
        assertEquals("HALF_DAY_LEAVE", outBeforeCancel.getStatus());

        shortBreak.setStatus("CANCELLED");
        leaveRequestRepository.saveAndFlush(shortBreak);
        attendanceService.removeLeaveFromAttendance(testEmployee.getId(), today, today);

        Attendance afterCancel = attendanceRepository.findByEmployeeIdAndDate(testEmployee.getId(), today).orElseThrow();
        assertEquals("LATE", afterCancel.getStatus(), "Removing SHORT_BREAK must re-evaluate 15:50 check-in as LATE");
    }

    @Test
    @DisplayName("Case 33: Biometric Excel prefers ACTIVE over TERMINATED duplicate name and exempts isAttendanceTracked=false")
    void testBiometricPrefersActiveOverTerminatedDuplicateAndHandlesExempt() throws Exception {
        LocalDate targetDate = LocalDate.now().minusDays(4);
        employeeRepository.save(Employee.builder()
                .firstName("Rohan")
                .lastName("Das")
                .email("rohan.old." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-33-OLD")
                .department("Engineering")
                .role("EMPLOYEE")
                .status("TERMINATED")
                .isAttendanceTracked(true)
                .build());
        Employee activeRohan = employeeRepository.save(Employee.builder()
                .firstName("Rohan")
                .lastName("Das")
                .email("rohan.new." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-33-NEW")
                .department("Engineering")
                .role("EMPLOYEE")
                .status("ACTIVE")
                .isAttendanceTracked(true)
                .lateArrivalAllowedUntil(LocalTime.of(11, 0))
                .build());
        Employee exemptEmp = employeeRepository.save(Employee.builder()
                .firstName("Exempt")
                .lastName("Exec")
                .email("exempt.bio." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-33-EX")
                .department("Leadership")
                .role("ADMIN")
                .status("ACTIVE")
                .isAttendanceTracked(false)
                .build());

        byte[] excelBytes;
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Punches");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("S.No");
            header.createCell(1).setCellValue("Employee Name");
            header.createCell(2).setCellValue("In 1");
            header.createCell(3).setCellValue("Out 1");

            Row r1 = sheet.createRow(1);
            r1.createCell(0).setCellValue(1);
            r1.createCell(1).setCellValue("Rohan Das");
            r1.createCell(2).setCellValue("10:45 AM");
            r1.createCell(3).setCellValue("07:00 PM");

            Row r2 = sheet.createRow(2);
            r2.createCell(0).setCellValue(2);
            r2.createCell(1).setCellValue("Exempt Exec");
            r2.createCell(2).setCellValue("-");
            r2.createCell(3).setCellValue("-");

            wb.write(bos);
            excelBytes = bos.toByteArray();
        }
        MockMultipartFile file = new MockMultipartFile("file", "bio_dup.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", excelBytes);

        BiometricImportSummaryDto summary = attendanceService.parseAndCommitBiometricExcel(file, targetDate);
        assertEquals(0, summary.getAbsentCount());
        assertEquals(0, summary.getLateCount());
        Attendance activeAtt = attendanceRepository.findByEmployeeIdAndDate(activeRohan.getId(), targetDate).orElseThrow();
        assertEquals("PRESENT", activeAtt.getStatus());
        Attendance exemptAtt = attendanceRepository.findByEmployeeIdAndDate(exemptEmp.getId(), targetDate).orElseThrow();
        assertEquals("EXEMPT", exemptAtt.getStatus());
    }

    @Test
    @DisplayName("Case 34: Standing pre-permissions + SHORT_BREAK compressed <240 mins still enforce anti-ghost HALF_DAY floor")
    void testCompressedPrePermissionsEnforceFourHourAntiGhostFloor() {
        LocalDate today = LocalDate.now();
        Employee ghostTested = employeeRepository.save(Employee.builder()
                .firstName("Floor")
                .lastName("Check")
                .email("floor." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-34-FL")
                .department("Engineering")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .lateArrivalAllowedUntil(LocalTime.of(12, 0))
                .earlyOutAllowedAfter(LocalTime.of(17, 0))
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(ghostTested.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(12, 0))
                .endTime(LocalTime.of(13, 55))
                .status("APPROVED")
                .build());

        attendanceService.checkIn(ghostTested.getId(), LocalTime.of(13, 55));
        Attendance outShort = attendanceService.checkOut(ghostTested.getId(), LocalTime.of(17, 0));
        assertEquals("HALF_DAY", outShort.getStatus(), "185 mins (< 240 floor) must mark HALF_DAY despite entry/exit waivers");

        Attendance outExtended = attendanceService.checkOut(ghostTested.getId(), LocalTime.of(18, 5));
        assertEquals("PRESENT", outExtended.getStatus(), "Reaching 250 mins (>= 240) recovers to PRESENT");
    }

    @Test
    @DisplayName("Case 35: Biometric Excel single punch (no checkOut) evaluates check-in cutoff cleanly without false HALF_DAY")
    void testBiometricSinglePunchEvaluatesLateCutoffOnly() throws Exception {
        LocalDate targetDate = LocalDate.now().minusDays(5);
        Employee onTimeSingle = employeeRepository.save(Employee.builder()
                .firstName("Single")
                .lastName("Ok")
                .email("single.ok." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-35-OK")
                .department("Engineering")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .build());
        Employee lateSingle = employeeRepository.save(Employee.builder()
                .firstName("Single")
                .lastName("Late")
                .email("single.late." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-35-LATE")
                .department("Engineering")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .build());

        MockMultipartFile okFile = buildBiometricWorkbook("Single Ok", "10:00 AM", "-");
        attendanceService.parseAndCommitBiometricExcel(okFile, targetDate);
        assertEquals("PRESENT", attendanceRepository.findByEmployeeIdAndDate(onTimeSingle.getId(), targetDate).orElseThrow().getStatus());

        MockMultipartFile lateFile = buildBiometricWorkbook("Single Late", "10:30 AM", "-");
        attendanceService.parseAndCommitBiometricExcel(lateFile, targetDate);
        assertEquals("LATE", attendanceRepository.findByEmployeeIdAndDate(lateSingle.getId(), targetDate).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("Case 36: Retroactive LATE_ARRIVAL + EARLY_OUT promotes LATE->PRESENT, then withdrawal restores LATE")
    void testRetroactiveTimePermissionsPromoteThenRemovalRestoresLate() {
        LocalDate today = LocalDate.now();
        attendanceService.checkIn(testEmployee.getId(), LocalTime.of(10, 45));
        Attendance initialOut = attendanceService.checkOut(testEmployee.getId(), LocalTime.of(18, 15));
        assertEquals("LATE", initialOut.getStatus());

        LeaveRequest latePerm = leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("LATE_ARRIVAL")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(10, 0))
                .endTime(LocalTime.of(11, 0))
                .status("APPROVED")
                .build());
        LeaveRequest earlyPerm = leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("EARLY_OUT")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(18, 0))
                .endTime(LocalTime.of(19, 0))
                .status("APPROVED")
                .build());

        attendanceService.reEvaluateAttendance(testEmployee.getId(), today);
        assertEquals("PRESENT", attendanceRepository.findByEmployeeIdAndDate(testEmployee.getId(), today).orElseThrow().getStatus());

        latePerm.setStatus("CANCELLED");
        earlyPerm.setStatus("CANCELLED");
        leaveRequestRepository.saveAllAndFlush(List.of(latePerm, earlyPerm));
        attendanceService.removeLeaveFromAttendance(testEmployee.getId(), today, today);

        assertEquals("LATE", attendanceRepository.findByEmployeeIdAndDate(testEmployee.getId(), today).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("Case 6: Pre-perm (10:30) + EARLY_OUT (17:00-19:00) + SHORT_BREAK (16:00-17:00), checkOut 15:59 -> LATE")
    void testChainedEarlyOutOneMinuteBeforeBoundaryIsLate() {
        LocalDate today = LocalDate.now();
        Employee emp = employeeRepository.save(Employee.builder()
                .firstName("EarlyMin")
                .lastName("Boundary")
                .email("earlymin." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-06-" + UUID.randomUUID().toString().substring(0, 6))
                .department("Engineering")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .lateArrivalAllowedUntil(LocalTime.of(10, 30))
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(emp.getId())
                .leaveType("EARLY_OUT")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(17, 0))
                .endTime(LocalTime.of(19, 0))
                .status("APPROVED")
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(emp.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(16, 0))
                .endTime(LocalTime.of(17, 0))
                .status("APPROVED")
                .build());

        attendanceService.checkIn(emp.getId(), LocalTime.of(10, 30));
        Attendance out1559 = attendanceService.checkOut(emp.getId(), LocalTime.of(15, 59));
        assertEquals("LATE", out1559.getStatus(), "15:59 is 1 min before chained early cutoff 16:00 and must mark LATE");
    }

    @Test
    @DisplayName("Case 9: Non-contiguous late pre-perm (10:30) + SHORT_BREAK (11:00-12:00), check-in 11:15 -> LATE")
    void testNonContiguousPrePermissionAndShortBreakGapMarksLate() {
        LocalDate today = LocalDate.now();
        Employee emp = employeeRepository.save(Employee.builder()
                .firstName("Gap")
                .lastName("Break")
                .email("gapbreak." + UUID.randomUUID() + "@company.com")
                .employeeCode("EMP-09-" + UUID.randomUUID().toString().substring(0, 6))
                .department("Engineering")
                .role("EMPLOYEE")
                .isAttendanceTracked(true)
                .lateArrivalAllowedUntil(LocalTime.of(10, 30))
                .build());
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(emp.getId())
                .leaveType("SHORT_BREAK")
                .startDate(today)
                .endDate(today)
                .startTime(LocalTime.of(11, 0))
                .endTime(LocalTime.of(12, 0))
                .status("APPROVED")
                .build());

        Attendance in1115 = attendanceService.checkIn(emp.getId(), LocalTime.of(11, 15));
        assertEquals("LATE", in1115.getStatus(), "Unexcused gap 10:30-11:00 prevents chaining SHORT_BREAK (11:00-12:00)");
    }

    @Test
    @DisplayName("Case 18: Manual markAttendance is blocked while on approved ON_LEAVE or WORK_FROM_HOME")
    void testMarkAttendanceBlockedOnApprovedLeaveAndWfh() {
        LocalDate today = LocalDate.now();
        leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(testEmployee.getId())
                .leaveType("WORK_FROM_HOME")
                .startDate(today)
                .endDate(today)
                .totalDays(1.0)
                .status("APPROVED")
                .build());

        assertThrows(IllegalStateException.class,
                () -> attendanceService.markAttendance(testEmployee.getId(), "PRESENT"));
    }

    @Test
    @DisplayName("Case 25 & Case 26: Biometric Excel rejects future dates and keeps unmatched names out of DB")
    void testBiometricFutureDateRejectedAndUnmatchedNameNoOrphanDbRow() throws Exception {
        MockMultipartFile futureFile = buildBiometricWorkbook("Phantom Unknown User", "10:00 AM", "07:00 PM");
        assertThrows(IllegalArgumentException.class,
                () -> attendanceService.parseAndCommitBiometricExcel(futureFile, LocalDate.now().plusDays(1)),
                "Future-date biometric upload must throw IllegalArgumentException");

        LocalDate pastDate = LocalDate.now().minusDays(6);
        long countBefore = attendanceRepository.count();
        MockMultipartFile unmatchedFile = buildBiometricWorkbook("Phantom Unknown User", "10:00 AM", "07:00 PM");
        BiometricImportSummaryDto summary = attendanceService.parseAndCommitBiometricExcel(unmatchedFile, pastDate);

        assertEquals(1, summary.getUnmatchedCount());
        assertEquals(1, summary.getRows().size());
        assertEquals("UNEXCUSED_ABSENT", summary.getRows().get(0).getStatus());
        assertNull(summary.getRows().get(0).getMatchedEmployeeId());
        assertEquals(countBefore, attendanceRepository.count(), "Unmatched employee rows must not be persisted to attendance table");
    }
}

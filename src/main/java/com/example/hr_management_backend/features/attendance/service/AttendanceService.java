package com.example.hr_management_backend.features.attendance.service;

import com.example.hr_management_backend.features.attendance.dto.AttendanceCalendarDayDto;
import com.example.hr_management_backend.features.attendance.dto.BiometricImportRowDto;
import com.example.hr_management_backend.features.attendance.dto.BiometricImportSummaryDto;
import com.example.hr_management_backend.features.attendance.model.Attendance;
import com.example.hr_management_backend.features.attendance.repository.AttendanceRepository;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.leaves.model.LeaveRequest;
import com.example.hr_management_backend.features.leaves.repository.LeaveRequestRepository;
import lombok.RequiredArgsConstructor;
import com.example.hr_management_backend.features.settings.service.SettingsService;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;
import java.util.Locale;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class AttendanceService {
    
    private final AttendanceRepository attendanceRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final EmployeeRepository employeeRepository;
    private final SettingsService settingsService;
    private final com.example.hr_management_backend.features.holidays.repository.HolidayRepository holidayRepository;

    @Transactional
    public Attendance checkIn(Long employeeId, LocalTime checkInTime) {
        LocalDate today = LocalDate.now();
        LocalTime effectiveInTime = checkInTime != null ? checkInTime : LocalTime.now();

        // Check if employee has an approved full-day non-WFH leave today (allow check-in if on single half-day leave)
        List<LeaveRequest> approvedLeaves = leaveRequestRepository.findApprovedLeavesForEmployeeInRange(employeeId, today, today);
        List<LeaveRequest> fullOrHalfLeaves = approvedLeaves.stream()
                .filter(l -> !isShortBreak(l.getLeaveType()) && !isEarlyOut(l.getLeaveType()) && !isLateArrival(l.getLeaveType()) && !isWfh(l.getLeaveType()))
                .toList();
        double totalDayLeaves = fullOrHalfLeaves.stream()
                .mapToDouble(l -> l.getTotalDays() != null ? l.getTotalDays() : 1.0)
                .sum();
        if (totalDayLeaves >= 1.0) {
            throw new IllegalStateException("Cannot check in: Employee is on approved leave today.");
        }
        LeaveRequest halfDayLeave = fullOrHalfLeaves.stream()
                .filter(l -> l.getTotalDays() != null && l.getTotalDays() == 0.5)
                .findFirst().orElse(null);

        Employee emp = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new IllegalArgumentException("Employee not found with ID: " + employeeId));

        Attendance attendance = attendanceRepository.findByEmployeeIdAndDate(employeeId, today)
                .orElseGet(() -> new Attendance(null, employeeId, today, effectiveInTime, null, "PRESENT"));

        // If employee has already checked in previously today, PRESERVE original check-in time!
        if (attendance.getCheckInTime() == null) {
            attendance.setCheckInTime(effectiveInTime);
        }

        // Determine late arrival status (apply half-day Session 1 offset BEFORE chaining time-based permissions)
        LocalTime lateCutoff = emp.getLateArrivalAllowedUntil() != null
                ? emp.getLateArrivalAllowedUntil()
                : getUniversalLateCutoff();

        if (halfDayLeave != null && !isSession2HalfDay(halfDayLeave)) {
            LocalTime afternoonCutoff = getUniversalLunchEnd().plusMinutes(getLateArrivalGraceMinutes());
            if (afternoonCutoff.isAfter(lateCutoff)) {
                lateCutoff = afternoonCutoff;
            }
        }
        LocalTime permissibleCutoff = resolvePermissibleLateCutoff(lateCutoff, approvedLeaves);

        String status;
        if (attendance.getCheckInTime().isAfter(permissibleCutoff)) {
            status = "LATE";
        } else {
            status = (halfDayLeave != null) ? "HALF_DAY_LEAVE" : "PRESENT";
        }

        if (attendance.getCheckOutTime() != null) {
            attendance.setTotalWorkingMinutes(calculateWorkingMinutes(attendance.getCheckInTime(), attendance.getCheckOutTime()));
        }
        attendance.setStatus(status);

        try {
            return attendanceRepository.save(attendance);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            log.warn("Concurrent duplicate checkIn detected for employeeId={} on {}. Returning existing record.", employeeId, today);
            return attendanceRepository.findByEmployeeIdAndDate(employeeId, today).orElse(attendance);
        }
    }

    @Transactional
    public Attendance checkOut(Long employeeId, LocalTime checkOutTime) {
        LocalDate today = LocalDate.now();
        LocalTime effectiveOutTime = checkOutTime != null ? checkOutTime : LocalTime.now();

        Attendance attendance = attendanceRepository.findByEmployeeIdAndDate(employeeId, today)
                .orElseThrow(() -> new IllegalStateException("Cannot check out: No check-in record found for today. Please check in first."));

        if (attendance.getCheckInTime() == null) {
            throw new IllegalStateException("Cannot check out: Check-in time is missing.");
        }

        attendance.setCheckOutTime(effectiveOutTime);
        Employee emp = employeeRepository.findById(employeeId).orElse(null);
        List<LeaveRequest> approvedLeaves = leaveRequestRepository.findApprovedLeavesForEmployeeInRange(employeeId, today, today);
        evaluateAndApplyDayStatus(attendance, emp, approvedLeaves);

        return attendanceRepository.save(attendance);
    }

    @Transactional
    public Attendance markAttendance(Long employeeId, String status) {
        LocalDate today = LocalDate.now();

        // Check if employee has an approved leave today
        if (leaveRequestRepository.isEmployeeOnApprovedLeave(employeeId, today)) {
            throw new IllegalStateException("Cannot mark attendance: Employee is on approved leave today.");
        }

        Attendance attendance = attendanceRepository.findByEmployeeIdAndDate(employeeId, today)
                .orElseGet(() -> new Attendance(null, employeeId, today, LocalTime.now(), null, status));

        if (attendance.getCheckInTime() == null) {
            attendance.setCheckInTime(LocalTime.now());
        }
        if (attendance.getCheckOutTime() != null) {
            attendance.setTotalWorkingMinutes(calculateWorkingMinutes(attendance.getCheckInTime(), attendance.getCheckOutTime()));
        }

        attendance.setStatus(status);

        return attendanceRepository.save(attendance);
    }

    @Transactional
    public void clearAllAttendance() {
        attendanceRepository.deleteAll();
        log.warn("All attendance records have been deleted from the database via clearAllAttendance()");
    }

    @Transactional
    public void syncLeaveToAttendance(Long employeeId, LocalDate startDate, LocalDate endDate) {
        syncLeaveToAttendance(employeeId, startDate, endDate, null, "CASUAL");
    }

    @Transactional
    public void syncLeaveToAttendance(Long employeeId, LocalDate startDate, LocalDate endDate, String leaveType) {
        syncLeaveToAttendance(employeeId, startDate, endDate, null, leaveType);
    }

    @Transactional
    public void syncLeaveToAttendance(Long employeeId, LocalDate startDate, LocalDate endDate, Double totalDays, String leaveType) {
        if (startDate == null || endDate == null) return;

        // Do not mark the day as ON_LEAVE if it is a time-based leave
        if (isShortBreak(leaveType) || isEarlyOut(leaveType) || isLateArrival(leaveType)) {
            // It's a time-based permission (late arrival, early out, short break)
            // Instead of marking ON_LEAVE, we must re-evaluate the attendance for these days retroactively.
            LocalDate current = startDate;
            while (!current.isAfter(endDate)) {
                reEvaluateAttendance(employeeId, current);
                current = current.plusDays(1);
            }
            return;
        }

        String applicableGroup = employeeId != null
                ? employeeRepository.findById(employeeId).map(Employee::getDepartment).orElse(null)
                : null;
        java.util.Set<LocalDate> generalHolidayDates = holidayRepository.findActiveGeneralHolidaysBetweenForGroup(startDate, endDate, applicableGroup)
                .stream()
                .map(com.example.hr_management_backend.features.holidays.model.Holiday::getDate)
                .collect(Collectors.toSet());

        LocalDate current = startDate;
        while (!current.isAfter(endDate)) {
            final LocalDate dateToSync = current;

            // Skip weekends and official General Holidays — leave does not consume them
            if (dateToSync.getDayOfWeek() == java.time.DayOfWeek.SATURDAY
                    || dateToSync.getDayOfWeek() == java.time.DayOfWeek.SUNDAY
                    || generalHolidayDates.contains(dateToSync)) {
                current = current.plusDays(1);
                continue;
            }

            // Use PRESENT (WFH) for Work From Home, HALF_DAY_LEAVE for 0.5-day requests on single-day leaves
            boolean isSingleDay = startDate.equals(endDate);
            String leaveStatus;
            if ("WORK_FROM_HOME".equalsIgnoreCase(leaveType) || "WFH".equalsIgnoreCase(leaveType)) {
                leaveStatus = "PRESENT (WFH)";
            } else if (isSingleDay && totalDays != null && totalDays == 0.5) {
                leaveStatus = "HALF_DAY_LEAVE";
            } else {
                leaveStatus = "ON_LEAVE";
            }

            Attendance attendance = attendanceRepository.findByEmployeeIdAndDate(employeeId, dateToSync)
                    .orElseGet(() -> new Attendance(null, employeeId, dateToSync, null, null, leaveStatus));

            attendance.setStatus(leaveStatus);
            attendanceRepository.save(attendance);
            log.info("Auto-synced attendance to {} for employeeId={} on date={}", leaveStatus, employeeId, dateToSync);

            current = current.plusDays(1);
        }
    }

    @Transactional
    public void removeLeaveFromAttendance(Long employeeId, LocalDate startDate, LocalDate endDate) {
        if (startDate == null || endDate == null) return;

        LocalDate current = startDate;
        while (!current.isAfter(endDate)) {
            final LocalDate dateToSync = current;
            attendanceRepository.findByEmployeeIdAndDate(employeeId, dateToSync).ifPresent(attendance -> {
                List<LeaveRequest> remainingDayLeaves = leaveRequestRepository
                        .findApprovedLeavesForEmployeeInRange(employeeId, dateToSync, dateToSync).stream()
                        .filter(l -> !isShortBreak(l.getLeaveType()) && !isEarlyOut(l.getLeaveType()) && !isLateArrival(l.getLeaveType()))
                        .toList();

                if (!remainingDayLeaves.isEmpty()) {
                    boolean hasWfh = remainingDayLeaves.stream().anyMatch(l -> isWfh(l.getLeaveType()));
                    double totalRemainingDays = remainingDayLeaves.stream()
                            .filter(l -> !isWfh(l.getLeaveType()))
                            .mapToDouble(l -> l.getTotalDays() != null ? l.getTotalDays() : 1.0)
                            .sum();
                    if (totalRemainingDays >= 1.0) {
                        attendance.setStatus("ON_LEAVE");
                        attendanceRepository.save(attendance);
                    } else if (totalRemainingDays == 0.5) {
                        if (attendance.getCheckInTime() != null || attendance.getCheckOutTime() != null) {
                            reEvaluateAttendance(employeeId, dateToSync);
                        } else {
                            attendance.setStatus("HALF_DAY_LEAVE");
                            attendanceRepository.save(attendance);
                        }
                    } else if (hasWfh) {
                        attendance.setStatus("PRESENT (WFH)");
                        attendanceRepository.save(attendance);
                    }
                    log.info("Preserved remaining approved leave status ({}) for employeeId={} on date={}",
                            attendance.getStatus(), employeeId, dateToSync);
                    return;
                }

                if ("ON_LEAVE".equalsIgnoreCase(attendance.getStatus())
                        || "HALF_DAY_LEAVE".equalsIgnoreCase(attendance.getStatus())
                        || "PAID_LEAVE".equalsIgnoreCase(attendance.getStatus())
                        || "LOP_LEAVE".equalsIgnoreCase(attendance.getStatus())
                        || "PRESENT (WFH)".equalsIgnoreCase(attendance.getStatus())) {
                    if (attendance.getCheckInTime() != null || attendance.getCheckOutTime() != null) {
                        reEvaluateAttendance(employeeId, dateToSync);
                    } else {
                        attendanceRepository.delete(attendance);
                    }
                    log.info("Removed leave status from attendance for employeeId={} on date={}", employeeId, dateToSync);
                } else if (attendance.getCheckInTime() != null || attendance.getCheckOutTime() != null) {
                    // Time-based permission cancelled/withdrawn: re-evaluate attendance to re-apply any late/early penalties
                    reEvaluateAttendance(employeeId, dateToSync);
                    log.info("Re-evaluated attendance after permission withdrawal for employeeId={} on date={}", employeeId, dateToSync);
                }
            });
            current = current.plusDays(1);
        }
    }

    @Transactional
    public void reEvaluateAttendance(Long employeeId, LocalDate date) {
        if (date.isAfter(LocalDate.now())) return; // Only re-evaluate past or current days

        attendanceRepository.findByEmployeeIdAndDate(employeeId, date).ifPresent(attendance -> {
            if (attendance.getCheckInTime() == null && attendance.getCheckOutTime() == null) {
                // No punch data exists, we can't do anything retroactive
                return;
            }

            Employee matched = employeeRepository.findById(employeeId).orElse(null);
            if (matched == null) return;

            List<LeaveRequest> approvedLeaves = leaveRequestRepository.findApprovedLeavesForEmployeeInRange(employeeId, date, date);
            evaluateAndApplyDayStatus(attendance, matched, approvedLeaves);

            attendanceRepository.save(attendance);
            log.info("Retroactively re-evaluated attendance for employeeId={}, date={} -> status={}",
                    employeeId, date, attendance.getStatus());
        });
    }

    private void evaluateAndApplyDayStatus(Attendance attendance, Employee matched, List<LeaveRequest> approvedLeaves) {
        LeaveRequest halfDayLeave = approvedLeaves.stream()
                .filter(l -> !isShortBreak(l.getLeaveType()) && !isEarlyOut(l.getLeaveType()) && !isLateArrival(l.getLeaveType())
                        && !isWfh(l.getLeaveType()) && l.getTotalDays() != null && l.getTotalDays() == 0.5)
                .findFirst().orElse(null);

        LocalTime firstIn = attendance.getCheckInTime();
        LocalTime lastOut = attendance.getCheckOutTime();
        if (firstIn == null) {
            attendance.setStatus("UNEXCUSED_ABSENT");
            return;
        }

        LocalTime effectiveLateCutoff = (matched != null && matched.getLateArrivalAllowedUntil() != null)
                ? matched.getLateArrivalAllowedUntil()
                : getUniversalLateCutoff();
        if (halfDayLeave != null && !isSession2HalfDay(halfDayLeave)) {
            LocalTime afternoonCutoff = getUniversalLunchEnd().plusMinutes(getLateArrivalGraceMinutes());
            if (afternoonCutoff.isAfter(effectiveLateCutoff)) {
                effectiveLateCutoff = afternoonCutoff;
            }
        }
        LocalTime permissibleLate = resolvePermissibleLateCutoff(effectiveLateCutoff, approvedLeaves);
        boolean isLateArrival = firstIn.isAfter(permissibleLate);

        boolean isEarlyDeparture = false;
        if (lastOut != null) {
            LocalTime effectiveEarlyCutoff = (matched != null && matched.getEarlyOutAllowedAfter() != null)
                    ? matched.getEarlyOutAllowedAfter()
                    : getUniversalEarlyCutoff();
            if (halfDayLeave != null && isSession2HalfDay(halfDayLeave)) {
                LocalTime session1End = getUniversalLunchStart();
                if (session1End.isBefore(effectiveEarlyCutoff)) {
                    effectiveEarlyCutoff = session1End;
                }
            }
            LocalTime permissibleEarly = resolvePermissibleEarlyCutoff(effectiveEarlyCutoff, approvedLeaves);
            isEarlyDeparture = lastOut.isBefore(permissibleEarly);
        }

        if (lastOut != null) {
            int totalMinutes = calculateWorkingMinutes(firstIn, lastOut);
            attendance.setTotalWorkingMinutes(totalMinutes);
            int minRequired = (halfDayLeave != null) ? 180 : 240;
            if (totalMinutes < minRequired) {
                attendance.setStatus("HALF_DAY");
                return;
            }
        }

        if (isLateArrival || isEarlyDeparture) {
            attendance.setStatus("LATE");
        } else if (halfDayLeave != null) {
            attendance.setStatus("HALF_DAY_LEAVE");
        } else {
            attendance.setStatus("PRESENT");
        }
    }

    @Transactional(readOnly = true)
    public List<Attendance> getAttendanceHistory(Long employeeId) {
        return attendanceRepository.findByEmployeeId(employeeId);
    }

    @Transactional(readOnly = true)
    public List<AttendanceCalendarDayDto> getMonthlyCalendarSummary(Long employeeId, int year, int month) {
        LocalDate startOfMonth = LocalDate.of(year, month, 1);
        LocalDate endOfMonth = startOfMonth.withDayOfMonth(startOfMonth.lengthOfMonth());
        LocalDate today = LocalDate.now();

        Optional<Employee> empOpt = employeeRepository.findById(employeeId);
        LocalTime customLateCutoff = empOpt.map(Employee::getLateArrivalAllowedUntil).orElse(null);
        LocalTime customEarlyCutoff = empOpt.map(Employee::getEarlyOutAllowedAfter).orElse(null);
        LocalTime defaultLateCutoff = customLateCutoff != null ? customLateCutoff : getUniversalLateCutoff();
        LocalTime defaultEarlyCutoff = customEarlyCutoff != null ? customEarlyCutoff : getUniversalEarlyCutoff();
        boolean isAttendanceTracked = !Boolean.FALSE.equals(empOpt.map(Employee::getIsAttendanceTracked).orElse(true));
        LocalDate joiningDate = empOpt.map(Employee::getJoiningDate).orElse(null);
        LocalDate relievingDate = empOpt.map(Employee::getRelievingDate).orElse(null);

        // Fetch attendance for the month
        Map<LocalDate, Attendance> attendanceMap = attendanceRepository
                .findByEmployeeIdAndDateBetween(employeeId, startOfMonth, endOfMonth)
                .stream()
                .collect(Collectors.toMap(Attendance::getDate, a -> a, (e1, e2) -> e1));

        // Fetch approved and pending leave requests scoped to this month (P3: avoids loading entire history)
        List<LeaveRequest> leaves = leaveRequestRepository.findActiveAndPendingInRange(employeeId, startOfMonth, endOfMonth);

        String applicableGroup = empOpt.map(Employee::getDepartment).orElse(null);
        // Fetch active General Holidays for the month in a single batch query scoped by applicableGroup
        Map<LocalDate, com.example.hr_management_backend.features.holidays.model.Holiday> generalHolidayMap = holidayRepository
                .findActiveGeneralHolidaysBetweenForGroup(startOfMonth, endOfMonth, applicableGroup)
                .stream()
                .collect(Collectors.toMap(com.example.hr_management_backend.features.holidays.model.Holiday::getDate, h -> h, (h1, h2) -> h1));

        List<AttendanceCalendarDayDto> summaryList = new ArrayList<>();

        for (LocalDate date = startOfMonth; !date.isAfter(endOfMonth); date = date.plusDays(1)) {
            boolean isWeekend = date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
            final LocalDate current = date;

            com.example.hr_management_backend.features.holidays.model.Holiday generalHoliday = generalHolidayMap.get(current);
            boolean isHoliday = generalHoliday != null;

            // Find ALL matching leaves for this date (not just the first one)
            List<LeaveRequest> dayLeaves = leaves.stream()
                    .filter(l -> l.getStartDate() != null && l.getEndDate() != null &&
                            !current.isBefore(l.getStartDate()) && !current.isAfter(l.getEndDate()))
                    .toList();

            // Separate full-day / half-day leaves from time-based (short break / early out / late arrival)
            List<LeaveRequest> fullOrHalfLeaves = dayLeaves.stream()
                    .filter(l -> !isShortBreak(l.getLeaveType()) && !isEarlyOut(l.getLeaveType()) && !isLateArrival(l.getLeaveType()))
                    .toList();
            LeaveRequest fullDayLeave = fullOrHalfLeaves.isEmpty() ? null : fullOrHalfLeaves.get(0);

            // Time-based permissions are ONLY considered active if APPROVED (pending passes do not mask punches)
            List<LeaveRequest> approvedTimeLeaves = dayLeaves.stream()
                    .filter(l -> (isShortBreak(l.getLeaveType()) || isEarlyOut(l.getLeaveType()) || isLateArrival(l.getLeaveType()))
                            && "APPROVED".equalsIgnoreCase(l.getStatus()))
                    .toList();

            // Priority: full-day leave takes precedence for calendar status; approved time-based is secondary
            LeaveRequest activeLeave = fullDayLeave != null ? fullDayLeave : (approvedTimeLeaves.isEmpty() ? null : approvedTimeLeaves.get(0));

            Attendance attendance = attendanceMap.get(current);

            String status;
            String statusLabel;
            String leaveType = activeLeave != null ? activeLeave.getLeaveType() : null;
            LocalTime checkIn = attendance != null ? attendance.getCheckInTime() : null;
            LocalTime checkOut = attendance != null ? attendance.getCheckOutTime() : null;

            if (joiningDate != null && current.isBefore(joiningDate) && checkIn == null) {
                status = "PRE_JOINING";
                statusLabel = "Pre-Joining";
            } else if (relievingDate != null && current.isAfter(relievingDate) && checkIn == null) {
                status = "RELIEVED";
                statusLabel = "Relieved";
            } else if (isWeekend) {
                status = "WEEKEND";
                statusLabel = "Weekend";
            } else if (isHoliday) {
                if (checkIn != null) {
                    status = "PRESENT";
                    statusLabel = "Present (Holiday: " + generalHoliday.getName() + ")";
                } else {
                    status = "HOLIDAY";
                    statusLabel = generalHoliday.getName() + " (Holiday)";
                }
            } else if (fullDayLeave != null && "PENDING".equalsIgnoreCase(fullDayLeave.getStatus()) && attendance == null) {
                status = "PENDING_LEAVE";
                statusLabel = "Pending " + (fullDayLeave.getLeaveType() != null ? fullDayLeave.getLeaveType().toUpperCase().replaceAll("_", " ") : "Leave") + " Approval";
            } else if (fullDayLeave != null) {
                boolean isSingleHalfDay = fullOrHalfLeaves.size() == 1
                        && fullDayLeave.getTotalDays() != null
                        && fullDayLeave.getTotalDays() == 0.5;
                boolean allWfh = fullOrHalfLeaves.stream().allMatch(l -> isWfh(l.getLeaveType()));
                boolean allUnpaid = fullOrHalfLeaves.stream()
                        .allMatch(l -> com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical.from(l.getLeaveType()).isUnpaid());
                boolean anyUnpaid = fullOrHalfLeaves.stream()
                        .anyMatch(l -> com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical.from(l.getLeaveType()).isUnpaid());
                if (allWfh) {
                    status = "PRESENT";
                    statusLabel = "Present (Work From Home)";
                } else if (isSingleHalfDay) {
                    status = "HALF_DAY_LEAVE";
                    String typeLabel = fullDayLeave.getLeaveType() != null
                            ? fullDayLeave.getLeaveType().toUpperCase().replaceAll("_", " ")
                            : "Leave";
                    statusLabel = "Half Day " + typeLabel + (checkIn != null ? " (Punches Logged)" : " Leave");
                } else if (allUnpaid) {
                    status = "LOP_LEAVE";
                    statusLabel = "Loss of Pay (Unpaid Leave)";
                } else if (anyUnpaid) {
                    status = "HALF_DAY_LEAVE";
                    statusLabel = "Paid + LOP Half-Day Leave";
                } else {
                    status = "PAID_LEAVE";
                    statusLabel = fullDayLeave.getLeaveType() != null ? fullDayLeave.getLeaveType().toUpperCase().replaceAll("_", " ") + " Leave" : "Approved Leave";
                }
            } else if (!isAttendanceTracked && checkIn == null) {
                status = "EXEMPT";
                statusLabel = "Exempt (Tracking Disabled)";
            } else if (attendance != null && "HALF_DAY".equalsIgnoreCase(attendance.getStatus())) {
                status = "HALF_DAY";
                statusLabel = "Half Day (< 4 hrs worked)";
            } else if (!approvedTimeLeaves.isEmpty() && checkIn != null) {
                status = (attendance != null && "LATE".equalsIgnoreCase(attendance.getStatus())) ? "LATE" : "PRESENT";
                List<String> pillBadges = approvedTimeLeaves.stream().map(l ->
                    (isShortBreak(l.getLeaveType()) ? "Short Break" : isEarlyOut(l.getLeaveType()) ? "Early Out" : "Late Pass")
                    + (l.getStartTime() != null && l.getEndTime() != null ? " (" + formatTime(l.getStartTime()) + " - " + formatTime(l.getEndTime()) + ")" : "")
                ).toList();
                statusLabel = ("LATE".equals(status) ? "Late: " : "Present: ") + String.join(" & ", pillBadges);
            } else if (!approvedTimeLeaves.isEmpty() && current.isAfter(today)) {
                status = "UPCOMING";
                statusLabel = "Upcoming Working Day";
            } else if (!approvedTimeLeaves.isEmpty()) {
                status = "UNEXCUSED_ABSENT";
                statusLabel = "Absent (Approved Permission)";
            } else if (attendance != null) {
                if (checkIn != null) {
                    if ("LATE".equalsIgnoreCase(attendance.getStatus())) {
                        status = "LATE";
                        statusLabel = checkIn.isAfter(defaultLateCutoff)
                                ? "Late Check-In (" + formatTime(checkIn) + ")"
                                : (checkOut != null && checkOut.isBefore(defaultEarlyCutoff)
                                        ? "Early Check-Out (" + formatTime(checkOut) + ")"
                                        : "Late / Early Out");
                    } else if (checkIn.isAfter(defaultLateCutoff)) {
                        status = "LATE";
                        statusLabel = "Late Check-In (" + formatTime(checkIn) + ")";
                    } else {
                        status = "PRESENT";
                        statusLabel = customLateCutoff != null && checkIn.isAfter(getUniversalLateCutoff())
                                ? "Present (Late Exemption Granted)"
                                : "Present (" + formatTime(checkIn) + ")";
                    }
                } else if ("PRESENT (WFH)".equalsIgnoreCase(attendance.getStatus())) {
                    status = "PRESENT";
                    statusLabel = "Present (Work From Home)";
                } else if ("ON_LEAVE".equalsIgnoreCase(attendance.getStatus()) || "PAID_LEAVE".equalsIgnoreCase(attendance.getStatus())) {
                    status = "PAID_LEAVE";
                    statusLabel = "On Leave";
                } else if ("LOP_LEAVE".equalsIgnoreCase(attendance.getStatus())) {
                    status = "LOP_LEAVE";
                    statusLabel = "Loss of Pay (Unpaid Leave)";
                } else if ("HALF_DAY_LEAVE".equalsIgnoreCase(attendance.getStatus())) {
                    status = "HALF_DAY_LEAVE";
                    statusLabel = "Half Day Leave";
                } else {
                    status = "UNEXCUSED_ABSENT";
                    statusLabel = "Absent (LOP)";
                }
            } else if (current.isAfter(today)) {
                status = "UPCOMING";
                statusLabel = "Upcoming Working Day";
            } else {
                status = "UNEXCUSED_ABSENT";
                statusLabel = "Absent (LOP)";
            }

            summaryList.add(AttendanceCalendarDayDto.builder()
                    .date(current)
                    .status(status)
                    .statusLabel(statusLabel)
                    .leaveType(leaveType)
                    .checkInTime(checkIn)
                    .checkOutTime(checkOut)
                    .isWeekend(isWeekend)
                    .isHoliday(isHoliday)
                    .totalWorkingMinutes((attendance != null && attendance.getTotalWorkingMinutes() != null) ? attendance.getTotalWorkingMinutes() : 0)
                    .build());
        }

        return summaryList;
    }

    private boolean isWfh(String leaveType) {
        return com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical.from(leaveType).isWfh();
    }

    private boolean isShortBreak(String leaveType) {
        return com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical.from(leaveType)
                == com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical.SHORT_BREAK;
    }

    private boolean isEarlyOut(String leaveType) {
        return com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical.from(leaveType)
                == com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical.EARLY_OUT;
    }

    private boolean isLateArrival(String leaveType) {
        return com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical.from(leaveType)
                == com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical.LATE_ARRIVAL;
    }

    private LocalTime resolvePermissibleLateCutoff(LocalTime baseLateCutoff, List<LeaveRequest> approvedLeaves) {
        LocalTime cutoff = baseLateCutoff;
        if (approvedLeaves == null || approvedLeaves.isEmpty()) {
            return cutoff;
        }
        LocalTime shiftStart = getUniversalShiftStart();
        boolean changed;
        do {
            changed = false;
            for (LeaveRequest l : approvedLeaves) {
                if (isLateArrival(l.getLeaveType())) {
                    LocalTime approvedUntil = l.getEndTime() != null ? l.getEndTime() : LocalTime.of(12, 0);
                    if (approvedUntil.isAfter(cutoff)) {
                        cutoff = approvedUntil;
                        changed = true;
                    }
                } else if (isShortBreak(l.getLeaveType())) {
                    LocalTime bStart = l.getStartTime() != null ? l.getStartTime() : shiftStart;
                    LocalTime bEnd = l.getEndTime() != null ? l.getEndTime() : LocalTime.of(12, 0);
                    if (!bStart.isAfter(cutoff) && bEnd.isAfter(cutoff)) {
                        cutoff = bEnd;
                        changed = true;
                    }
                }
            }
        } while (changed);
        return cutoff;
    }

    private LocalTime resolvePermissibleEarlyCutoff(LocalTime baseEarlyCutoff, List<LeaveRequest> approvedLeaves) {
        LocalTime cutoff = baseEarlyCutoff;
        if (approvedLeaves == null || approvedLeaves.isEmpty()) {
            return cutoff;
        }
        boolean changed;
        do {
            changed = false;
            for (LeaveRequest l : approvedLeaves) {
                if (isEarlyOut(l.getLeaveType())) {
                    LocalTime approvedStart = l.getStartTime() != null ? l.getStartTime() : LocalTime.of(17, 0);
                    if (approvedStart.isBefore(cutoff)) {
                        cutoff = approvedStart;
                        changed = true;
                    }
                } else if (isShortBreak(l.getLeaveType())) {
                    LocalTime bStart = l.getStartTime() != null ? l.getStartTime() : LocalTime.of(17, 0);
                    if (l.getEndTime() != null && !l.getEndTime().isBefore(cutoff) && bStart.isBefore(cutoff)) {
                        cutoff = bStart;
                        changed = true;
                    }
                }
            }
        } while (changed);
        return cutoff;
    }

    private String formatTime(LocalTime time) {
        if (time == null) return "";
        return time.format(DateTimeFormatter.ofPattern("hh:mm a", Locale.ENGLISH));
    }

    /**
     * Ephemeral parsing and batch execution of Biometric Punch Machine Excel File.
     * Processes file input stream directly in-memory and saves attendance batch atomically.
     */
    @Transactional
    public BiometricImportSummaryDto parseAndCommitBiometricExcel(MultipartFile file, LocalDate targetDate) {
        final LocalDate activeDate = targetDate != null ? targetDate : LocalDate.now();
        if (activeDate.isAfter(LocalDate.now())) {
            throw new IllegalArgumentException("Cannot import biometric attendance for future dates (" + activeDate + ").");
        }

        List<Employee> allEmployees = employeeRepository.findAll();
        Map<String, Employee> biometricNameMap = new HashMap<>();
        Map<String, Employee> fullNameMap = new HashMap<>();

        for (Employee emp : allEmployees) {
            boolean isActive = !"TERMINATED".equalsIgnoreCase(emp.getStatus()) && !"INACTIVE".equalsIgnoreCase(emp.getStatus());
            if (emp.getBiometricName() != null && !emp.getBiometricName().isBlank()) {
                String bioKey = emp.getBiometricName().replaceAll("\\s+", " ").trim().toLowerCase();
                biometricNameMap.merge(bioKey, emp, (existing, incoming) -> {
                    boolean existingActive = !"TERMINATED".equalsIgnoreCase(existing.getStatus()) && !"INACTIVE".equalsIgnoreCase(existing.getStatus());
                    return (!existingActive && isActive) ? incoming : existing;
                });
            }
            String fullName = (emp.getFirstName() + " " + emp.getLastName()).replaceAll("\\s+", " ").trim().toLowerCase();
            fullNameMap.merge(fullName, emp, (existing, incoming) -> {
                boolean existingActive = !"TERMINATED".equalsIgnoreCase(existing.getStatus()) && !"INACTIVE".equalsIgnoreCase(existing.getStatus());
                return (!existingActive && isActive) ? incoming : existing;
            });
        }

        // Internal helper to collect all punches across multiple rows/cells per employee
        class EmployeePunchCollector {
            final String rawName;
            final Employee matched;
            final List<LocalTime> punches = new ArrayList<>();

            EmployeePunchCollector(String rawName, Employee matched) {
                this.rawName = rawName;
                this.matched = matched;
            }
        }

        Map<String, EmployeePunchCollector> aggregatedCollectors = new LinkedHashMap<>();

        try (Workbook workbook = getBeautifiedWorkbook(file)) {
            Sheet sheet = workbook.getSheetAt(0);

            int nameColIndex = 1;
            int startRowIndex = 1;

            Row headerRow = sheet.getRow(0);
            if (headerRow != null) {
                for (int c = 0; c < headerRow.getLastCellNum(); c++) {
                    Cell cell = headerRow.getCell(c);
                    if (cell != null) {
                        String cellVal = getCellValueAsString(cell).replaceAll("\\s+", " ").trim().toLowerCase();
                        if (cellVal.contains("name") || cellVal.contains("employee")) {
                            nameColIndex = c;
                            break;
                        }
                    }
                }
            }

            for (int r = startRowIndex; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                if (row == null) continue;

                Cell nameCell = row.getCell(nameColIndex);
                if (nameCell == null && nameColIndex > 0) nameCell = row.getCell(0);
                if (nameCell == null) continue;

                String rawName = getCellValueAsString(nameCell).replaceAll("\\s+", " ").trim();
                if (rawName.isBlank() || "S.No.".equalsIgnoreCase(rawName) || "Name".equalsIgnoreCase(rawName) || "S.No".equalsIgnoreCase(rawName) || "Employee Name".equalsIgnoreCase(rawName)) {
                    continue;
                }

                List<LocalTime> rowTimes = new ArrayList<>();
                for (int c = nameColIndex + 1; c < row.getLastCellNum(); c++) {
                    Cell cell = row.getCell(c);
                    if (cell != null) {
                        LocalTime parsed = parseTimeCell(cell);
                        if (parsed != null) {
                            rowTimes.add(parsed);
                        }
                    }
                }

                String key = rawName.toLowerCase();
                Employee matched = biometricNameMap.get(key);
                if (matched == null) matched = fullNameMap.get(key);

                String groupKey = matched != null ? "EMP_" + matched.getId() : "NAME_" + key;
                EmployeePunchCollector collector = aggregatedCollectors.get(groupKey);
                if (collector == null) {
                    collector = new EmployeePunchCollector(rawName, matched);
                    aggregatedCollectors.put(groupKey, collector);
                }
                collector.punches.addAll(rowTimes);
            }

            // Pre-fetch all approved leaves and existing attendance for target date in single batch queries (P3 perf optimization: eliminates N+1 queries)
            Map<Long, List<LeaveRequest>> approvedLeavesMap = leaveRequestRepository
                    .findAllApprovedForDate(activeDate)
                    .stream()
                    .collect(Collectors.groupingBy(LeaveRequest::getEmployeeId));

            Map<Long, Attendance> existingAttendanceMap = attendanceRepository
                    .findByDate(activeDate)
                    .stream()
                    .collect(Collectors.toMap(Attendance::getEmployeeId, a -> a, (a1, a2) -> a1));

            List<BiometricImportRowDto> parsedRows = new ArrayList<>();
            Map<Long, Attendance> attendanceMapToSave = new LinkedHashMap<>();

            int presentCount = 0;
            int lateCount = 0;
            int absentCount = 0;
            int unmatchedCount = 0;

            for (EmployeePunchCollector collector : aggregatedCollectors.values()) {
                String rawName = collector.rawName;
                Employee matched = collector.matched;
                List<LocalTime> times = collector.punches;
                Collections.sort(times);

                LocalTime firstIn = !times.isEmpty() ? times.get(0) : null;
                LocalTime lastOut = times.size() > 1 ? times.get(times.size() - 1) : null;

                LocalTime lateCutoff = getUniversalLateCutoff();
                if (matched != null && matched.getLateArrivalAllowedUntil() != null) {
                    lateCutoff = matched.getLateArrivalAllowedUntil();
                }

                String status;
                String statusLabel;

                LocalTime effectiveLateCutoff = (matched != null && matched.getLateArrivalAllowedUntil() != null)
                        ? matched.getLateArrivalAllowedUntil()
                        : lateCutoff;

                if (matched == null) {
                    unmatchedCount++;
                    status = "UNEXCUSED_ABSENT";
                    statusLabel = "Unmatched Biometric Name (" + rawName + ")";
                } else if (Boolean.FALSE.equals(matched.getIsAttendanceTracked())) {
                    status = "EXEMPT";
                    statusLabel = "Tracking Disabled";
                } else if (firstIn == null) {
                    List<LeaveRequest> approvedLeaves = approvedLeavesMap.getOrDefault(matched.getId(), List.of());
                    boolean hasWfh = approvedLeaves.stream().anyMatch(l -> isWfh(l.getLeaveType()));
                    boolean hasOtherLeave = approvedLeaves.stream()
                            .anyMatch(l -> !isShortBreak(l.getLeaveType()) && !isEarlyOut(l.getLeaveType())
                                    && !isLateArrival(l.getLeaveType()) && !isWfh(l.getLeaveType()));
                    if (hasWfh) {
                        presentCount++;
                        status = "PRESENT (WFH)";
                        statusLabel = "Present (WFH Approved)";
                    } else if (hasOtherLeave) {
                        status = "PAID_LEAVE";
                        statusLabel = "On Approved Leave";
                    } else {
                        absentCount++;
                        status = "UNEXCUSED_ABSENT";
                        statusLabel = "Absent (No Punches)";
                    }
                } else {
                    // Check active approved leaves for short break / early out / full day leave (using pre-fetched map)
                    List<LeaveRequest> approvedLeaves = approvedLeavesMap.getOrDefault(matched.getId(), List.of());
                    LeaveRequest fullDayLeave = approvedLeaves.stream()
                            .filter(l -> !isShortBreak(l.getLeaveType()) && !isEarlyOut(l.getLeaveType()) && !isLateArrival(l.getLeaveType()))
                            .findFirst().orElse(null);
                    LeaveRequest shortBreakLeave = approvedLeaves.stream().filter(l -> isShortBreak(l.getLeaveType())).findFirst().orElse(null);
                    LeaveRequest earlyOutLeave = approvedLeaves.stream().filter(l -> isEarlyOut(l.getLeaveType())).findFirst().orElse(null);
                    LeaveRequest lateArrivalLeave = approvedLeaves.stream().filter(l -> isLateArrival(l.getLeaveType())).findFirst().orElse(null);

                    if (fullDayLeave != null) {
                        String flType = fullDayLeave.getLeaveType() != null ? fullDayLeave.getLeaveType().toUpperCase() : "";
                        if ("WORK_FROM_HOME".equals(flType) || "WFH".equals(flType)) {
                            status = "PRESENT (WFH)";
                            statusLabel = "Present (WFH Approved)";
                            presentCount++;
                        } else {
                            boolean isHalfDay = fullDayLeave.getTotalDays() != null && fullDayLeave.getTotalDays() == 0.5;
                            status = isHalfDay ? "HALF_DAY_LEAVE" : "ON_LEAVE";
                            statusLabel = (isHalfDay ? "Half Day Leave (" : "On Approved Leave (") + fullDayLeave.getLeaveType().toUpperCase().replaceAll("_", " ") + ") - Biometric Punched";
                        }
                    } else {
                        // 1. Evaluate firstIn (Late Arrival check across all approved morning/chained permissions)
                        LocalTime permissibleLateCutoff = resolvePermissibleLateCutoff(effectiveLateCutoff, approvedLeaves);
                        boolean isLate = firstIn.isAfter(permissibleLateCutoff);
                        String lateReason = isLate
                                ? "Late Arrival (" + formatTime(firstIn)
                                        + (permissibleLateCutoff.isAfter(effectiveLateCutoff)
                                                ? " - Approved until " + formatTime(permissibleLateCutoff)
                                                : "")
                                        + ")"
                                : null;

                        // 2. Evaluate lastOut (Early Out check across all approved evening/chained permissions)
                        boolean isLeftEarly = false;
                        String earlyReason = null;
                        LocalTime effectiveEarlyCutoff = (matched != null && matched.getEarlyOutAllowedAfter() != null)
                                ? matched.getEarlyOutAllowedAfter()
                                : getUniversalEarlyCutoff();

                        if (lastOut != null) {
                            LocalTime permissibleEarlyCutoff = resolvePermissibleEarlyCutoff(effectiveEarlyCutoff, approvedLeaves);
                            if (lastOut.isBefore(permissibleEarlyCutoff)) {
                                isLeftEarly = true;
                                earlyReason = "Left Early (" + formatTime(lastOut)
                                        + (permissibleEarlyCutoff.isBefore(effectiveEarlyCutoff)
                                                ? " - Approved from " + formatTime(permissibleEarlyCutoff)
                                                : "")
                                        + ")";
                            }
                        }

                        // 3. Evaluate total working duration (minimum 4 hours / 240 mins) to prevent Ghost Attendance exploit
                        int totalMinutes = (firstIn != null && lastOut != null)
                                ? calculateWorkingMinutes(firstIn, lastOut)
                                : 0;

                        if (firstIn != null && lastOut != null && totalMinutes < 240) {
                            status = "HALF_DAY";
                            statusLabel = "Half Day (< 4 hrs worked: " + (totalMinutes / 60) + "h " + (totalMinutes % 60) + "m)";
                            lateCount++;
                        } else if (isLate) {
                            lateCount++;
                            status = "LATE";
                            statusLabel = lateReason;
                        } else if (isLeftEarly) {
                            lateCount++;
                            status = "LATE";
                            statusLabel = earlyReason;
                        } else {
                            presentCount++;
                            status = "PRESENT";
                            if (shortBreakLeave != null) {
                                LocalTime bStart = shortBreakLeave.getStartTime() != null ? shortBreakLeave.getStartTime() : getUniversalShiftStart();
                                LocalTime bEnd = shortBreakLeave.getEndTime() != null ? shortBreakLeave.getEndTime() : LocalTime.of(12, 0);
                                statusLabel = "Present (Approved Short Break: " + formatTime(bStart) + " - " + formatTime(bEnd) + ")";
                            } else if (lateArrivalLeave != null) {
                                LocalTime approvedLate = lateArrivalLeave.getEndTime() != null ? lateArrivalLeave.getEndTime() : LocalTime.of(12, 0);
                                statusLabel = "Present (Approved Late Arrival up to " + formatTime(approvedLate) + ")";
                            } else if (earlyOutLeave != null) {
                                LocalTime approvedEarly = earlyOutLeave.getStartTime() != null ? earlyOutLeave.getStartTime() : LocalTime.of(17, 0);
                                statusLabel = "Present (Approved Early Out from " + formatTime(approvedEarly) + ")";
                            } else if (matched != null && matched.getLateArrivalAllowedUntil() != null && firstIn.isAfter(lateCutoff)) {
                                statusLabel = "Present (Late Exemption Granted)";
                            } else if (matched != null && matched.getEarlyOutAllowedAfter() != null && lastOut != null && lastOut.isBefore(getUniversalEarlyCutoff())) {
                                statusLabel = "Present (Early Out Exemption Granted)";
                            } else {
                                statusLabel = "Present (" + formatTime(firstIn) + ")";
                            }
                        }
                    }
                }

                if (matched != null) {
                    List<LeaveRequest> appLeaves = approvedLeavesMap.getOrDefault(matched.getId(), List.of());
                    List<LeaveRequest> nonWfhFullOrHalfLeaves = appLeaves.stream()
                            .filter(l -> !isShortBreak(l.getLeaveType()) && !isEarlyOut(l.getLeaveType()) && !isLateArrival(l.getLeaveType()) && !isWfh(l.getLeaveType()))
                            .toList();
                    if (!nonWfhFullOrHalfLeaves.isEmpty()) {
                        boolean isSingleHalfDay = nonWfhFullOrHalfLeaves.size() == 1
                                && nonWfhFullOrHalfLeaves.get(0).getTotalDays() != null
                                && nonWfhFullOrHalfLeaves.get(0).getTotalDays() == 0.5;
                        boolean isUnpaid = nonWfhFullOrHalfLeaves.stream()
                                .allMatch(l -> com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical.from(l.getLeaveType()).isUnpaid());
                        if (isSingleHalfDay) {
                            status = "HALF_DAY_LEAVE";
                            statusLabel = (firstIn != null || lastOut != null)
                                    ? "Half Day Leave (Punches Logged)"
                                    : "Half Day Leave (No Punches)";
                        } else if (isUnpaid) {
                            status = "LOP_LEAVE";
                            statusLabel = "On Unpaid Leave (Punches Logged)";
                        } else {
                            status = "PAID_LEAVE";
                            statusLabel = "On Approved Leave (Punches Logged)";
                        }
                    }

                    final Long empId = matched.getId();
                    final LocalTime inTime = firstIn;
                    final LocalTime outTime = lastOut;
                    final String attStatus = status;

                    Attendance att = existingAttendanceMap.getOrDefault(empId,
                            new Attendance(null, empId, activeDate, inTime, outTime, attStatus));

                    att.setCheckInTime(firstIn);
                    att.setCheckOutTime(lastOut);
                    if (firstIn != null && lastOut != null) {
                        att.setTotalWorkingMinutes(calculateWorkingMinutes(firstIn, lastOut));
                    }
                    att.setStatus(status);
                    attendanceMapToSave.put(empId, att);
                }

                parsedRows.add(BiometricImportRowDto.builder()
                        .employeeName(rawName)
                        .matchedEmployeeId(matched != null ? matched.getId() : null)
                        .matchedEmployeeName(matched != null ? matched.getFirstName() + " " + matched.getLastName() : null)
                        .firstInTime(firstIn)
                        .lastOutTime(lastOut)
                        .status(status)
                        .statusLabel(statusLabel)
                        .isMatched(matched != null)
                        .build());
            }

            if (!attendanceMapToSave.isEmpty()) {
                attendanceRepository.saveAll(attendanceMapToSave.values());
                log.info("Batch imported biometric attendance: saved {} records for date={}", attendanceMapToSave.size(), activeDate);
            }

            return BiometricImportSummaryDto.builder()
                    .targetDate(activeDate)
                    .totalProcessed(parsedRows.size())
                    .presentCount(presentCount)
                    .lateCount(lateCount)
                    .absentCount(absentCount)
                    .unmatchedCount(unmatchedCount)
                    .rows(parsedRows)
                    .build();

        } catch (Exception e) {
            log.error("Failed to parse biometric excel file: {}", e.getMessage(), e);
            throw new RuntimeException("Error processing biometric Excel file: " + e.getMessage());
        }
    }

    private String getCellValueAsString(Cell cell) {
        if (cell == null) return "";
        return switch (cell.getCellType()) {
            case STRING -> cell.getStringCellValue();
            case NUMERIC -> DateUtil.isCellDateFormatted(cell) ? cell.getDateCellValue().toString() : String.valueOf((long) cell.getNumericCellValue());
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            default -> "";
        };
    }

    private LocalTime parseTimeCell(Cell cell) {
        try {
            if (cell.getCellType() == CellType.NUMERIC) {
                if (DateUtil.isCellDateFormatted(cell)) {
                    Date date = cell.getDateCellValue();
                    Calendar cal = Calendar.getInstance();
                    cal.setTime(date);
                    return LocalTime.of(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
                } else {
                    double val = cell.getNumericCellValue();
                    if (val > 0 && val < 1.0) { // Excel fractional day representation of time
                        long totalSec = Math.round(val * 86400.0);
                        return LocalTime.ofSecondOfDay(totalSec % 86400);
                    }
                }
            }

            String text = getCellValueAsString(cell);
            if (text == null) return null;
            text = text.replaceAll("\\s+", " ").trim().toUpperCase(Locale.ENGLISH);
            if (text.isBlank() || "-".equals(text) || text.contains("#")) return null;

            if (text.contains("AM") || text.contains("PM")) {
                DateTimeFormatter fmt = new DateTimeFormatterBuilder()
                        .parseCaseInsensitive()
                        .appendPattern("[hh:mm:ss a][hh:mm a][h:m:s a][h:m a][hh:mma][h:ma]")
                        .toFormatter(Locale.ENGLISH);
                return LocalTime.parse(text, fmt);
            } else {
                DateTimeFormatter fmt = new DateTimeFormatterBuilder()
                        .parseCaseInsensitive()
                        .appendPattern("[HH:mm:ss][HH:mm][H:m:s][H:m]")
                        .toFormatter(Locale.ENGLISH);
                return LocalTime.parse(text, fmt);
            }
        } catch (Exception e) {
            return null;
        }
    }

    private LocalTime getUniversalShiftStart() {
        try {
            return LocalTime.parse(settingsService.getSetting("shiftStartTime"));
        } catch (Exception e) {
            return LocalTime.of(10, 0);
        }
    }

    private LocalTime getUniversalShiftEnd() {
        try {
            return LocalTime.parse(settingsService.getSetting("shiftEndTime"));
        } catch (Exception e) {
            return LocalTime.of(19, 0);
        }
    }

    private int calculateWorkingMinutes(LocalTime start, LocalTime end) {
        if (start == null || end == null) {
            return 0;
        }
        int minutes = (int) java.time.Duration.between(start, end).toMinutes();
        return minutes < 0 ? minutes + 24 * 60 : minutes;
    }

    private boolean isSession2HalfDay(LeaveRequest leave) {
        if (leave == null) return false;
        String s1 = leave.getStartSession() != null ? leave.getStartSession().toUpperCase() : "";
        String s2 = leave.getEndSession() != null ? leave.getEndSession().toUpperCase() : "";
        return s1.contains("2") || s1.contains("SECOND") || s1.contains("AFTERNOON")
                || s2.contains("2") || s2.contains("SECOND") || s2.contains("AFTERNOON");
    }

    private LocalTime getUniversalLunchStart() {
        try {
            String val = settingsService.getSetting("lunchStartTime");
            return (val != null && !val.isBlank()) ? LocalTime.parse(val) : LocalTime.of(14, 0);
        } catch (Exception e) {
            return LocalTime.of(14, 0);
        }
    }

    private LocalTime getUniversalLunchEnd() {
        try {
            String val = settingsService.getSetting("lunchEndTime");
            return (val != null && !val.isBlank()) ? LocalTime.parse(val) : LocalTime.of(15, 0);
        } catch (Exception e) {
            return LocalTime.of(15, 0);
        }
    }

    private long getLateArrivalGraceMinutes() {
        try {
            String graceStr = settingsService.getSetting("lateArrivalGraceMinutes");
            return (graceStr != null && !graceStr.isEmpty()) ? Long.parseLong(graceStr) : 15L;
        } catch (Exception e) {
            return 15L;
        }
    }

    private LocalTime getUniversalLateCutoff() {
        try {
            String graceStr = settingsService.getSetting("lateArrivalGraceMinutes");
            long grace = (graceStr != null && !graceStr.isEmpty()) ? Long.parseLong(graceStr) : 15L;
            return getUniversalShiftStart().plusMinutes(grace);
        } catch (Exception e) {
            return LocalTime.of(10, 15);
        }
    }

    private LocalTime getUniversalEarlyCutoff() {
        try {
            String graceStr = settingsService.getSetting("earlyOutGraceMinutes");
            long grace = (graceStr != null && !graceStr.isEmpty()) ? Long.parseLong(graceStr) : 0L;
            return getUniversalShiftEnd().minusMinutes(grace);
        } catch (Exception e) {
            return LocalTime.of(19, 0);
        }
    }

    private Workbook getBeautifiedWorkbook(MultipartFile file) throws IOException {
        return WorkbookFactory.create(file.getInputStream());
    }
}





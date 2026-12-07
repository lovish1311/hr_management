package com.example.hr_management_backend.features.payroll.service;

import com.example.hr_management_backend.features.attendance.model.Attendance;
import com.example.hr_management_backend.features.attendance.repository.AttendanceRepository;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.leaves.model.LeaveRequest;
import com.example.hr_management_backend.features.leaves.repository.LeaveRequestRepository;
import com.example.hr_management_backend.features.payroll.dto.*;
import com.example.hr_management_backend.features.payroll.model.*;
import com.example.hr_management_backend.features.payroll.repository.*;
import com.example.hr_management_backend.features.holidays.model.Holiday;
import com.example.hr_management_backend.features.holidays.repository.HolidayRepository;
import com.example.hr_management_backend.features.notifications.service.OutboxNotificationService;
import com.example.hr_management_backend.features.payroll.arrears.ArrearsService;
import com.example.hr_management_backend.features.payroll.tax.TaxCalculatorFactory;
import com.example.hr_management_backend.features.payroll.tax.TaxDeclarationDto;
import com.example.hr_management_backend.features.payroll.tax.TaxRegime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.YearMonth;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class PayrollProcessingService {

    private final SalaryStructureRepository salaryStructureRepository;
    private final MonthlyPayrollInputRepository monthlyPayrollInputRepository;
    private final PayrollRecordRepository payrollRecordRepository;
    private final EmployeeRepository employeeRepository;
    private final AttendanceRepository attendanceRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final HolidayRepository holidayRepository;
    private final TaxCalculatorFactory taxCalculatorFactory;
    private final ArrearsService arrearsService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private OutboxNotificationService outboxNotificationService;

    // =========================================================================
    // 1. SALARY STRUCTURE (MASTER CONFIG)
    // =========================================================================

    @Transactional
    public SalaryStructureDto saveSalaryStructure(SalaryStructureDto dto) {
        if (dto.getBasicPay() == null || dto.getBasicPay().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Basic Pay must be greater than zero.");
        }

        Employee employee = employeeRepository.findById(dto.getEmployeeId())
                .orElseThrow(() -> new IllegalArgumentException("Employee not found with ID: " + dto.getEmployeeId()));

        boolean targetActive = dto.getIsActive() == null || Boolean.TRUE.equals(dto.getIsActive());

        // Deactivate previous active structures for this employee
        if (targetActive) {
            List<SalaryStructure> existing = salaryStructureRepository
                    .findByEmployeeIdOrderByEffectiveDateDesc(dto.getEmployeeId());
            for (SalaryStructure s : existing) {
                if (Boolean.TRUE.equals(s.getIsActive()) && (dto.getId() == null || !s.getId().equals(dto.getId()))) {
                    s.setIsActive(false);
                    salaryStructureRepository.save(s);
                }
            }
        }

        SalaryStructure entity;
        if (dto.getId() != null) {
            entity = salaryStructureRepository.findById(dto.getId())
                    .orElseGet(SalaryStructure::new);
        } else {
            entity = new SalaryStructure();
        }

        entity.setEmployeeId(employee.getId());
        entity.setBasicPay(dto.getBasicPay());
        entity.setHra(dto.getHra() != null ? dto.getHra() : BigDecimal.ZERO);
        entity.setConveyanceAllowance(dto.getConveyanceAllowance() != null ? dto.getConveyanceAllowance() : BigDecimal.ZERO);
        entity.setMedicalAllowance(dto.getMedicalAllowance() != null ? dto.getMedicalAllowance() : BigDecimal.ZERO);
        entity.setSpecialAllowance(dto.getSpecialAllowance() != null ? dto.getSpecialAllowance() : BigDecimal.ZERO);

        entity.setPfContribution(dto.getPfContribution() != null ? dto.getPfContribution() : BigDecimal.ZERO);
        entity.setEsiContribution(dto.getEsiContribution() != null ? dto.getEsiContribution() : BigDecimal.ZERO);
        entity.setProfessionalTax(dto.getProfessionalTax() != null ? dto.getProfessionalTax() : BigDecimal.valueOf(200));
        entity.setTaxRegime(dto.getTaxRegime() != null ? dto.getTaxRegime().toUpperCase() : "NEW");
        entity.setDeclared80C(dto.getDeclared80C());
        entity.setDeclared80D(dto.getDeclared80D());
        entity.setMonthlyTdsOverride(dto.getMonthlyTdsOverride());

        entity.setEffectiveDate(dto.getEffectiveDate() != null ? dto.getEffectiveDate() : LocalDate.now());
        entity.setIsActive(targetActive);

        SalaryStructure saved = salaryStructureRepository.save(entity);
        try {
            arrearsService.autoDetectAndQueueStructuralArrears(employee.getId(), LocalDate.now().getMonth().name(), LocalDate.now().getYear());
        } catch (Exception e) {
            log.warn("Arrears auto-detection notice for employee {}: {}", employee.getId(), e.getMessage());
        }
        return mapToSalaryStructureDto(saved, employee);
    }

    @Transactional(readOnly = true)
    public SalaryStructureDto getSalaryStructure(Long employeeId) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new IllegalArgumentException("Employee not found with ID: " + employeeId));

        return salaryStructureRepository.findByEmployeeIdAndIsActiveTrue(employeeId)
                .map(s -> mapToSalaryStructureDto(s, employee))
                .orElseGet(() -> createDefaultStructureDto(employee));
    }

    @Transactional(readOnly = true)
    public List<SalaryStructureDto> getAllActiveSalaryStructures() {
        List<Employee> employees = employeeRepository.findAll();
        Map<Long, Employee> empMap = employees.stream().collect(Collectors.toMap(Employee::getId, e -> e));

        List<SalaryStructure> activeStructures = salaryStructureRepository.findByIsActiveTrue();
        Set<Long> configuredEmpIds = activeStructures.stream().map(SalaryStructure::getEmployeeId).collect(Collectors.toSet());

        List<SalaryStructureDto> result = new ArrayList<>();
        for (SalaryStructure s : activeStructures) {
            Employee emp = empMap.get(s.getEmployeeId());
            if (emp != null) {
                result.add(mapToSalaryStructureDto(s, emp));
            }
        }

        // For any employee without a structure, offer a default baseline
        for (Employee emp : employees) {
            if (!configuredEmpIds.contains(emp.getId())) {
                result.add(createDefaultStructureDto(emp));
            }
        }

        return result;
    }

    // =========================================================================
    // 2. MONTHLY PAYROLL INPUTS (PRE-PAYROLL VARIABLES)
    // =========================================================================

    @Transactional
    public MonthlyPayrollInputDto saveMonthlyPayrollInput(MonthlyPayrollInputDto dto) {
        String month = normalizeMonth(dto.getPayrollMonth());
        Integer year = dto.getPayrollYear() != null ? dto.getPayrollYear() : LocalDate.now().getYear();
        validatePayPeriodNotFuture(month, year);
        validatePayPeriodNotPublished(month, year);

        MonthlyPayrollInput input = monthlyPayrollInputRepository
                .findByEmployeeIdAndPayrollMonthIgnoreCaseAndPayrollYear(dto.getEmployeeId(), month, year)
                .orElseGet(() -> MonthlyPayrollInput.builder()
                        .employeeId(dto.getEmployeeId())
                        .payrollMonth(month)
                        .payrollYear(year)
                        .build());

        if (Boolean.TRUE.equals(input.getIsLocked())) {
            throw new IllegalStateException("Cannot modify payroll inputs for " + month + " " + year + " because inputs are locked.");
        }

        if (dto.getAdHocBonus() != null && dto.getAdHocBonus().compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Ad-hoc bonus cannot be negative.");
        }
        if (dto.getAdHocDeduction() != null && dto.getAdHocDeduction().compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Ad-hoc deduction cannot be negative.");
        }
        if (dto.getArrearsAmount() != null && dto.getArrearsAmount().compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Arrears amount cannot be negative.");
        }
        if (dto.getDeclared80C() != null && dto.getDeclared80C().compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Declared 80C cannot be negative.");
        }
        if (dto.getDeclared80D() != null && dto.getDeclared80D().compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Declared 80D cannot be negative.");
        }

        input.setLopDays(dto.getLopDays() != null ? Math.max(0.0, dto.getLopDays()) : 0.0);
        input.setOvertimeHours(dto.getOvertimeHours() != null ? Math.max(0.0, dto.getOvertimeHours()) : 0.0);
        input.setAdHocBonus(dto.getAdHocBonus() != null ? dto.getAdHocBonus() : BigDecimal.ZERO);
        input.setAdHocDeduction(dto.getAdHocDeduction() != null ? dto.getAdHocDeduction() : BigDecimal.ZERO);
        input.setArrearsAmount(dto.getArrearsAmount() != null ? dto.getArrearsAmount() : BigDecimal.ZERO);
        input.setTaxRegime(dto.getTaxRegime() != null && !dto.getTaxRegime().isBlank() ? dto.getTaxRegime().trim().toUpperCase() : null);
        input.setDeclared80C(dto.getDeclared80C());
        input.setDeclared80D(dto.getDeclared80D());
        input.setIsExempt(Boolean.TRUE.equals(dto.getIsExempt()));
        input.setNotes(dto.getNotes());

        MonthlyPayrollInput saved = monthlyPayrollInputRepository.save(input);
        Employee emp = employeeRepository.findById(dto.getEmployeeId()).orElse(null);
        return mapToMonthlyPayrollInputDto(saved, emp);
    }

    @Transactional(readOnly = true)
    public List<MonthlyPayrollInputDto> getMonthlyPayrollInputs(String monthStr, Integer year) {
        String month = normalizeMonth(monthStr);
        List<MonthlyPayrollInput> inputs = monthlyPayrollInputRepository.findByPayrollMonthIgnoreCaseAndPayrollYear(month, year);
        Map<Long, MonthlyPayrollInput> inputMap = inputs.stream().collect(Collectors.toMap(MonthlyPayrollInput::getEmployeeId, i -> i));

        List<Employee> employees = employeeRepository.findAll();
        List<MonthlyPayrollInputDto> result = new ArrayList<>();

        Map<Long, BigDecimal> activeStructureGrossMap = salaryStructureRepository.findByIsActiveTrue().stream()
                .filter(s -> s.getEmployeeId() != null && s.getTotalFixedGross() != null)
                .collect(Collectors.toMap(SalaryStructure::getEmployeeId, SalaryStructure::getTotalFixedGross, (a, b) -> a));

        YearMonth ym = YearMonth.of(year, parseMonthNumber(month));
        for (Employee emp : employees) {
            if (!isEmployeeEligibleForPayrollMonth(emp, ym)) {
                continue;
            }
            MonthlyPayrollInput input = inputMap.get(emp.getId());
            if (input != null) {
                BigDecimal fixedGross = activeStructureGrossMap.getOrDefault(emp.getId(), BigDecimal.valueOf(40000.0));
                result.add(mapToMonthlyPayrollInputDto(input, emp, fixedGross));
            } else {
                // Return unlocked zero-state for review with O(1) in-memory fixedGross lookup
                BigDecimal fixedGross = activeStructureGrossMap.getOrDefault(emp.getId(), BigDecimal.valueOf(40000.0));

                result.add(MonthlyPayrollInputDto.builder()
                        .employeeId(emp.getId())
                        .employeeName(emp.getFirstName() + " " + emp.getLastName())
                        .employeeCode(emp.getEmployeeCode())
                        .department(emp.getDepartment())
                        .fixedGross(fixedGross)
                        .payrollMonth(month)
                        .payrollYear(year)
                        .lopDays(0.0)
                        .overtimeHours(0.0)
                        .adHocBonus(BigDecimal.ZERO)
                        .adHocDeduction(BigDecimal.ZERO)
                        .isLocked(false)
                        .isExempt(Boolean.TRUE.equals(emp.getIsPayrollExempt()))
                        .build());
            }
        }
        return result;
    }

    @Transactional
    public List<MonthlyPayrollInputDto> syncMonthlyPayrollInputsFromAttendance(String monthStr, Integer year) {
        validatePayPeriodNotFuture(monthStr, year);
        String month = normalizeMonth(monthStr);
        validatePayPeriodNotPublished(month, year);

        int monthNum = parseMonthNumber(month);
        YearMonth ym = YearMonth.of(year, monthNum);
        LocalDate start = ym.atDay(1);
        LocalDate end = ym.atEndOfMonth();

        List<Employee> employees = employeeRepository.findAll();
        Map<Long, Employee> empMap = employees.stream()
                .collect(Collectors.toMap(Employee::getId, Function.identity(), (a, b) -> a));
        List<MonthlyPayrollInputDto> updated = new ArrayList<>();

        // Fetch company & department-scoped general holidays once for the cycle (zero N+1 queries)
        Set<LocalDate> allGroupHolidays = new HashSet<>();
        Map<String, Set<LocalDate>> holidaysByGroup = new HashMap<>();
        for (Object[] row : holidayRepository.findActiveGeneralHolidayWithGroupBetween(start, end)) {
            Holiday h = (Holiday) row[0];
            String grp = row[1] != null ? row[1].toString().trim().toUpperCase() : "ALL";
            if ("ALL".equals(grp)) {
                allGroupHolidays.add(h.getDate());
            } else {
                holidaysByGroup.computeIfAbsent(grp, k -> new HashSet<>()).add(h.getDate());
            }
        }

        // Batch pre-fetch all monthly inputs, approved leaves, attendances, and pending arrears (O(1) memory lookup)
        List<MonthlyPayrollInput> existingInputs = monthlyPayrollInputRepository.findByPayrollMonthIgnoreCaseAndPayrollYear(month, year);
        Map<Long, MonthlyPayrollInput> existingInputMap = existingInputs.stream()
                .collect(Collectors.toMap(MonthlyPayrollInput::getEmployeeId, Function.identity(), (a, b) -> a));

        List<LeaveRequest> allApprovedLeaves = leaveRequestRepository.findAllApprovedLeavesInRange(start, end);
        Map<Long, List<LeaveRequest>> leavesByEmp = allApprovedLeaves.stream()
                .collect(Collectors.groupingBy(LeaveRequest::getEmployeeId));

        List<Attendance> allAttendances = attendanceRepository.findByDateBetween(start, end);
        Map<Long, Map<LocalDate, Attendance>> attendanceByEmpAndDate = allAttendances.stream()
                .filter(a -> a.getEmployeeId() != null && a.getDate() != null)
                .collect(Collectors.groupingBy(
                        Attendance::getEmployeeId,
                        Collectors.toMap(Attendance::getDate, Function.identity(), (a1, a2) -> a1)
                ));

        Map<Long, BigDecimal> pendingArrearsByEmp = arrearsService.getPendingArrearsTotalsByEmployee(month, year);
        List<MonthlyPayrollInput> inputsToSave = new ArrayList<>();

        for (Employee emp : employees) {
            if (!isEmployeeEligibleForPayrollMonth(emp, ym)) {
                continue;
            }
            MonthlyPayrollInput input = existingInputMap.get(emp.getId());
            if (input == null) {
                input = MonthlyPayrollInput.builder()
                        .employeeId(emp.getId())
                        .payrollMonth(month)
                        .payrollYear(year)
                        .isLocked(false)
                        .isExempt(Boolean.TRUE.equals(emp.getIsPayrollExempt()))
                        .build();
            }

            if (Boolean.TRUE.equals(input.getIsLocked())) {
                continue; // Do not overwrite if HR previously locked this month
            }

            BigDecimal pendingArrears = pendingArrearsByEmp.getOrDefault(emp.getId(), BigDecimal.ZERO);

            // Exemption check 1: If employee attendance tracking is disabled, 0 LOP
            if (Boolean.FALSE.equals(emp.getIsAttendanceTracked())) {
                input.setLopDays(0.0);
                input.setNotes("Employee attendance tracking is EXEMPT");
                input.setArrearsAmount(pendingArrears);
                inputsToSave.add(input);
                continue;
            }

            // Evaluation bounds: up to today if in current month, or end of month if in past, capped by relievingDate
            LocalDate today = LocalDate.now();
            LocalDate evalEnd = end.isAfter(today) ? today : end;
            if (emp.getRelievingDate() != null && emp.getRelievingDate().isBefore(evalEnd)) {
                evalEnd = emp.getRelievingDate();
            }
            LocalDate evalStart = (emp.getJoiningDate() != null && emp.getJoiningDate().isAfter(start))
                    ? emp.getJoiningDate()
                    : start;

            List<LeaveRequest> leaves = leavesByEmp.getOrDefault(emp.getId(), Collections.emptyList());
            Map<LocalDate, Attendance> attendanceMap = attendanceByEmpAndDate.getOrDefault(emp.getId(), Collections.emptyMap());

            double totalLopDays = 0.0;
            int missingSheetDays = 0;

            Set<LocalDate> empDeptHolidays = (emp.getDepartment() != null && !emp.getDepartment().isBlank())
                    ? holidaysByGroup.getOrDefault(emp.getDepartment().trim().toUpperCase(), Collections.emptySet())
                    : Collections.emptySet();

            if (!evalStart.isAfter(evalEnd)) {
                for (LocalDate date = evalStart; !date.isAfter(evalEnd); date = date.plusDays(1)) {
                    // 1. Skip weekends (Saturday & Sunday) and applicable published public holidays
                    if (date.getDayOfWeek() == DayOfWeek.SATURDAY
                            || date.getDayOfWeek() == DayOfWeek.SUNDAY
                            || allGroupHolidays.contains(date)
                            || empDeptHolidays.contains(date)) {
                        continue;
                    }

                    // 2. Check approved non-time-based leave requests
                    LocalDate d = date;
                    List<LeaveRequest> dayLeaves = leaves.stream()
                            .filter(l -> !Boolean.TRUE.equals(l.getIsTimeBased()))
                            .filter(l -> !d.isBefore(l.getStartDate()) && !d.isAfter(l.getEndDate()))
                            .toList();

                    if (!dayLeaves.isEmpty()) {
                        double coveredPaidDays = 0.0;
                        double unpaidLeaveDays = 0.0;
                        for (LeaveRequest l : dayLeaves) {
                            double days = computePerDayLeaveFraction(l, d);
                            if (com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical.from(l.getLeaveType()).isUnpaid()) {
                                unpaidLeaveDays += days;
                            } else {
                                coveredPaidDays += days;
                            }
                        }
                        totalLopDays += Math.min(1.0, unpaidLeaveDays);
                        if (coveredPaidDays + unpaidLeaveDays >= 1.0) {
                            continue;
                        }
                        // Half-day leave: check attendance for the remaining half-day
                        Attendance att = attendanceMap.get(date);
                        if (att == null) {
                            totalLopDays += 0.5;
                            missingSheetDays++;
                        } else {
                            String status = att.getStatus() != null ? att.getStatus().toUpperCase() : "";
                            boolean missingHalfPunches = "HALF_DAY_LEAVE".equals(status)
                                    && att.getCheckInTime() == null
                                    && att.getCheckOutTime() == null;
                            if ("LOP_LEAVE".equals(status) || "UNEXCUSED_ABSENT".equals(status) || "ABSENT".equals(status) || missingHalfPunches) {
                                totalLopDays += 0.5;
                                if (missingHalfPunches) {
                                    missingSheetDays++;
                                }
                            }
                        }
                        continue;
                    }

                    // 3. Check recorded attendance log
                    Attendance att = attendanceMap.get(date);
                    if (att != null) {
                        String status = att.getStatus() != null ? att.getStatus().toUpperCase() : "";
                        if ("LOP_LEAVE".equals(status) || "UNEXCUSED_ABSENT".equals(status) || "ABSENT".equals(status)) {
                            totalLopDays += 1.0;
                        } else if ("HALF_DAY".equals(status) || "HALF_DAY_LEAVE".equals(status)) {
                            totalLopDays += 0.5;
                        }
                    } else {
                        // 4. BIOMETRIC GAP / MISSING SHEET POLICY:
                        // No biometric sheet or punch exists for this working day!
                        totalLopDays += 1.0;
                        missingSheetDays++;
                    }
                }
            }

            input.setLopDays(totalLopDays);
            if (input.getOvertimeHours() == null) input.setOvertimeHours(0.0);
            if (input.getAdHocBonus() == null) input.setAdHocBonus(BigDecimal.ZERO);
            if (input.getAdHocDeduction() == null) input.setAdHocDeduction(BigDecimal.ZERO);
            input.setArrearsAmount(pendingArrears);

            if (missingSheetDays > 0) {
                input.setNotes("Synced: " + totalLopDays + " LOP days (including " + missingSheetDays + " missing biometric sheet days)");
            } else {
                input.setNotes("Auto-synced from attendance logs on " + today);
            }

            inputsToSave.add(input);
        }

        Map<Long, BigDecimal> activeStructureGrossMap = salaryStructureRepository.findByIsActiveTrue().stream()
                .filter(s -> s.getEmployeeId() != null && s.getTotalFixedGross() != null)
                .collect(Collectors.toMap(SalaryStructure::getEmployeeId, SalaryStructure::getTotalFixedGross, (a, b) -> a));

        List<MonthlyPayrollInput> savedInputs = monthlyPayrollInputRepository.saveAll(inputsToSave);
        for (MonthlyPayrollInput saved : savedInputs) {
            Employee emp = empMap.get(saved.getEmployeeId());
            if (emp != null) {
                BigDecimal fixedGross = activeStructureGrossMap.getOrDefault(emp.getId(), BigDecimal.valueOf(40000.0));
                updated.add(mapToMonthlyPayrollInputDto(saved, emp, fixedGross));
            }
        }

        log.info("Synced attendance with biometric gap policy for {} {} across {} employees.", month, year, updated.size());
        return updated;
    }

    @Transactional
    public void setLockStateForMonth(String monthStr, Integer year, boolean lock) {
        validatePayPeriodNotFuture(monthStr, year);
        String month = normalizeMonth(monthStr);
        validatePayPeriodNotPublished(month, year);

        List<Employee> allEmployees = employeeRepository.findAll();
        Map<Long, MonthlyPayrollInput> existingInputMap = monthlyPayrollInputRepository
                .findByPayrollMonthIgnoreCaseAndPayrollYear(month, year).stream()
                .collect(Collectors.toMap(MonthlyPayrollInput::getEmployeeId, i -> i, (a, b) -> a));
        List<MonthlyPayrollInput> toSave = new ArrayList<>(allEmployees.size());

        for (Employee emp : allEmployees) {
            MonthlyPayrollInput input = existingInputMap.getOrDefault(emp.getId(), MonthlyPayrollInput.builder()
                    .employeeId(emp.getId())
                    .payrollMonth(month)
                    .payrollYear(year)
                    .lopDays(0.0)
                    .overtimeHours(0.0)
                    .adHocBonus(BigDecimal.ZERO)
                    .adHocDeduction(BigDecimal.ZERO)
                    .isExempt(Boolean.TRUE.equals(emp.getIsPayrollExempt()))
                    .build());
            input.setIsLocked(lock);
            toSave.add(input);
        }
        monthlyPayrollInputRepository.saveAll(toSave);
        log.info("Payroll inputs for {} {} lock status updated to: {} across {} employees.", month, year, lock, toSave.size());
    }

    // =========================================================================
    // 3. CORE CALCULATION ENGINE
    // =========================================================================

    @Transactional
    public List<PayrollRecordDto> processBatchPayroll(String monthStr, Integer year) {
        validatePayPeriodNotFuture(monthStr, year);
        String month = normalizeMonth(monthStr);
        validatePayPeriodNotPublished(month, year);

        int monthNum = parseMonthNumber(month);
        YearMonth ym = YearMonth.of(year, monthNum);
        int daysInMonth = ym.lengthOfMonth();

        List<Employee> employees = employeeRepository.findAll();
        if (employees.isEmpty()) {
            return Collections.emptyList();
        }

        // ── BATCH PREFETCH (O(1) DATABASE ROUNDTRIPS) ─────────────────────────
        List<MonthlyPayrollInput> inputs = monthlyPayrollInputRepository
                .findByPayrollMonthIgnoreCaseAndPayrollYear(month, year);
        Map<Long, MonthlyPayrollInput> inputMap = inputs.stream()
                .collect(Collectors.toMap(MonthlyPayrollInput::getEmployeeId, i -> i, (a, b) -> a));

        List<SalaryStructure> activeStructures = salaryStructureRepository.findByIsActiveTrue();
        Map<Long, SalaryStructure> structureMap = activeStructures.stream()
                .collect(Collectors.toMap(SalaryStructure::getEmployeeId, s -> s, (a, b) -> a));

        List<PayrollRecord> existingRecords = payrollRecordRepository
                .findByPayrollMonthIgnoreCaseAndPayrollYear(month, year);
        Map<Long, PayrollRecord> existingRecordMap = existingRecords.stream()
                .collect(Collectors.toMap(PayrollRecord::getEmployeeId, r -> r, (a, b) -> a));
        Map<Long, BigDecimal> pendingArrearsByEmp = arrearsService != null
                ? arrearsService.getPendingArrearsTotalsByEmployee(month, year)
                : java.util.Collections.emptyMap();

        List<PayrollRecord> recordsToPersist = new ArrayList<>(employees.size());
        LocalDateTime now = LocalDateTime.now();

        for (Employee emp : employees) {
            if (!isEmployeeEligibleForPayrollMonth(emp, ym)) {
                continue;
            }
            MonthlyPayrollInput input = inputMap.get(emp.getId());
            if (input == null) {
                input = MonthlyPayrollInput.builder()
                        .employeeId(emp.getId())
                        .payrollMonth(month)
                        .payrollYear(year)
                        .lopDays(0.0)
                        .overtimeHours(0.0)
                        .adHocBonus(BigDecimal.ZERO)
                        .adHocDeduction(BigDecimal.ZERO)
                        .isLocked(false)
                        .isExempt(Boolean.TRUE.equals(emp.getIsPayrollExempt()))
                        .build();
            }

            // Payroll Exemption handling: exempt records have zero payout and do not export to bank files
            if (Boolean.TRUE.equals(input.getIsExempt()) || Boolean.TRUE.equals(emp.getIsPayrollExempt())) {
                PayrollRecord exemptRecord = existingRecordMap.getOrDefault(emp.getId(), new PayrollRecord());

                exemptRecord.setEmployeeId(emp.getId());
                exemptRecord.setEmployeeName(emp.getFirstName() + " " + emp.getLastName());
                exemptRecord.setEmployeeCode(emp.getEmployeeCode());
                exemptRecord.setDesignation(emp.getDesignation());
                exemptRecord.setDepartment(emp.getDepartment());
                exemptRecord.setBankAccountNumber(emp.getEmployeeCode() != null ? "EXEMPT" : "");
                exemptRecord.setPayrollMonth(month);
                exemptRecord.setPayrollYear(year);
                exemptRecord.setTotalDaysInMonth(daysInMonth);
                exemptRecord.setPaidDays(0.0);
                exemptRecord.setLopDays(0.0);
                exemptRecord.setOvertimeHours(0.0);
                exemptRecord.setMasterFixedGross(BigDecimal.ZERO);
                exemptRecord.setCalculatedBasic(BigDecimal.ZERO);
                exemptRecord.setCalculatedHra(BigDecimal.ZERO);
                exemptRecord.setCalculatedConveyance(BigDecimal.ZERO);
                exemptRecord.setCalculatedMedical(BigDecimal.ZERO);
                exemptRecord.setCalculatedSpecial(BigDecimal.ZERO);
                exemptRecord.setOvertimeAmount(BigDecimal.ZERO);
                exemptRecord.setAdHocBonus(BigDecimal.ZERO);
                exemptRecord.setArrearsAmount(BigDecimal.ZERO);
                exemptRecord.setCalculatedPf(BigDecimal.ZERO);
                exemptRecord.setCalculatedEsi(BigDecimal.ZERO);
                exemptRecord.setCalculatedPt(BigDecimal.ZERO);
                exemptRecord.setLopDeductionAmount(BigDecimal.ZERO);
                exemptRecord.setAdHocDeduction(BigDecimal.ZERO);
                exemptRecord.setCalculatedTds(BigDecimal.ZERO);
                exemptRecord.setTotalGrossPay(BigDecimal.ZERO);
                exemptRecord.setTotalDeductions(BigDecimal.ZERO);
                exemptRecord.setNetPay(BigDecimal.ZERO);
                exemptRecord.setStatus(PayrollStatus.EXEMPT);
                exemptRecord.setProcessedAt(now);

                recordsToPersist.add(exemptRecord);
                continue;
            }

            SalaryStructure structure = structureMap.get(emp.getId());
            if (structure == null) {
                structure = createDefaultStructureEntity(emp);
            }

            PayrollRecord record = calculatePayrollRecord(
                    emp, structure, input, daysInMonth, month, year,
                    existingRecordMap.get(emp.getId()),
                    pendingArrearsByEmp.getOrDefault(emp.getId(), BigDecimal.ZERO)
            );
            record.setStatus(PayrollStatus.DRAFT);
            record.setProcessedAt(now);

            recordsToPersist.add(record);
        }

        List<PayrollRecord> savedRecords = payrollRecordRepository.saveAll(recordsToPersist);
        List<PayrollRecordDto> calculated = savedRecords.stream()
                .map(this::mapToPayrollRecordDto)
                .toList();

        log.info("Batch payroll calculated for {} {} across {} employees in bulk.", month, year, calculated.size());
        return calculated;
    }


    @Transactional
    public void verifyBatchPayroll(String monthStr, Integer year) {
        String month = normalizeMonth(monthStr);
        List<PayrollRecord> records = payrollRecordRepository.findByPayrollMonthIgnoreCaseAndPayrollYear(month, year);
        if (records.isEmpty()) {
            throw new IllegalStateException("No payroll records exist for " + month + " " + year + ". Process payroll first.");
        }
        List<PayrollRecord> toVerify = new ArrayList<>();
        for (PayrollRecord r : records) {
            if (r.getStatus() == PayrollStatus.DRAFT) {
                r.setStatus(PayrollStatus.VERIFIED);
                toVerify.add(r);
            }
        }
        if (!toVerify.isEmpty()) {
            payrollRecordRepository.saveAll(toVerify);
        }
        log.info("Batch payroll for {} {} transitioned to VERIFIED.", month, year);
    }

    // =========================================================================
    // 4. POST-PAYROLL & PUBLISHING (ESS & ADMIN)
    // =========================================================================

    @Transactional
    public void publishBatchPayroll(String monthStr, Integer year) {
        validatePayPeriodNotFuture(monthStr, year);
        String month = normalizeMonth(monthStr);
        List<PayrollRecord> records = payrollRecordRepository.findByPayrollMonthIgnoreCaseAndPayrollYear(month, year);
        if (records.isEmpty()) {
            throw new IllegalStateException("No payroll records exist for " + month + " " + year + " to publish.");
        }

        boolean hasUnverifiedDrafts = records.stream()
                .anyMatch(r -> r.getStatus() == PayrollStatus.DRAFT);
        if (hasUnverifiedDrafts) {
            throw new IllegalStateException("Cannot publish payroll containing unverified DRAFT records. Please run verifyBatchPayroll first.");
        }

        LocalDateTime now = LocalDateTime.now();
        List<PayrollRecord> recordsToPublish = new ArrayList<>();
        Map<Long, UUID> empToRecordId = new HashMap<>();
        for (PayrollRecord r : records) {
            if (r.getStatus() == PayrollStatus.VERIFIED) {
                r.setStatus(PayrollStatus.PUBLISHED);
                r.setPublishedAt(now);
                recordsToPublish.add(r);
                empToRecordId.put(r.getEmployeeId(), r.getId());
            } else if (r.getStatus() == PayrollStatus.EXEMPT) {
                r.setPublishedAt(now);
                recordsToPublish.add(r);
            }
        }
        if (!recordsToPublish.isEmpty()) {
            payrollRecordRepository.saveAll(recordsToPublish);
        }
        if (arrearsService != null && !empToRecordId.isEmpty()) {
            arrearsService.markArrearsAsProcessedBatch(empToRecordId, month, year);
        }

        if (outboxNotificationService != null && !empToRecordId.isEmpty()) {
            for (Long empId : empToRecordId.keySet()) {
                try {
                    outboxNotificationService.enqueueNotification(
                            null,
                            empId,
                            null,
                            "Payslip Published",
                            "Your payslip for " + month + " " + year + " is now available to view and download.",
                            Map.of("type", "PAYSLIP_PUBLISHED", "month", month, "year", String.valueOf(year)),
                            now
                    );
                } catch (Exception e) {
                    log.warn("Failed to enqueue payslip notification for employeeId={}: {}", empId, e.getMessage());
                }
            }
        }

        // Auto-lock all monthly inputs for this period to prevent future modifications
        List<Employee> allEmployees = employeeRepository.findAll();
        Map<Long, MonthlyPayrollInput> existingInputMap = monthlyPayrollInputRepository
                .findByPayrollMonthIgnoreCaseAndPayrollYear(month, year).stream()
                .collect(Collectors.toMap(MonthlyPayrollInput::getEmployeeId, i -> i, (a, b) -> a));
        List<MonthlyPayrollInput> inputsToLock = new ArrayList<>(allEmployees.size());
        for (Employee emp : allEmployees) {
            MonthlyPayrollInput input = existingInputMap.getOrDefault(emp.getId(), MonthlyPayrollInput.builder()
                    .employeeId(emp.getId())
                    .payrollMonth(month)
                    .payrollYear(year)
                    .lopDays(0.0)
                    .overtimeHours(0.0)
                    .adHocBonus(BigDecimal.ZERO)
                    .adHocDeduction(BigDecimal.ZERO)
                    .isExempt(Boolean.TRUE.equals(emp.getIsPayrollExempt()))
                    .build());
            input.setIsLocked(true);
            inputsToLock.add(input);
        }
        monthlyPayrollInputRepository.saveAll(inputsToLock);

        log.info("Batch payroll for {} {} PUBLISHED. Verified records transitioned to PUBLISHED, EXEMPT preserved, inputs locked.", month, year);
    }

    @Transactional(readOnly = true)
    public List<PayrollRecordDto> getPayslipsForEmployee(Long employeeId, boolean onlyPublished) {
        List<PayrollRecord> records;
        if (onlyPublished) {
            records = payrollRecordRepository.findByEmployeeIdAndStatusOrderByPayrollYearDescProcessedAtDesc(
                    employeeId, PayrollStatus.PUBLISHED);
        } else {
            records = payrollRecordRepository.findByEmployeeIdOrderByPayrollYearDescProcessedAtDesc(employeeId);
        }

        return records.stream().map(this::mapToPayrollRecordDto).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public PayrollRecordDto getPayslipById(UUID recordId) {
        PayrollRecord record = payrollRecordRepository.findById(recordId)
                .orElseThrow(() -> new IllegalArgumentException("Payslip not found with ID: " + recordId));
        return mapToPayrollRecordDto(record);
    }

    @Transactional(readOnly = true)
    public List<PayrollRecordDto> getPayrollRecordsForMonth(String monthStr, Integer year) {
        String month = normalizeMonth(monthStr);
        List<PayrollRecord> records = payrollRecordRepository.findByPayrollMonthIgnoreCaseAndPayrollYear(month, year);
        return records.stream().map(this::mapToPayrollRecordDto).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public PayrollSummaryDto getPayrollSummary(String monthStr, Integer year) {
        String month = normalizeMonth(monthStr);
        List<PayrollRecord> records = payrollRecordRepository.findByPayrollMonthIgnoreCaseAndPayrollYear(month, year);

        BigDecimal grossTotal = BigDecimal.ZERO;
        BigDecimal deductionsTotal = BigDecimal.ZERO;
        BigDecimal netTotal = BigDecimal.ZERO;

        int draft = 0;
        int verified = 0;
        int published = 0;
        int exempt = 0;
        List<String> anomalies = new ArrayList<>();

        for (PayrollRecord r : records) {
            if (r.getTotalGrossPay() != null) grossTotal = grossTotal.add(r.getTotalGrossPay());
            if (r.getTotalDeductions() != null) deductionsTotal = deductionsTotal.add(r.getTotalDeductions());
            if (r.getNetPay() != null) netTotal = netTotal.add(r.getNetPay());

            if (r.getStatus() == PayrollStatus.DRAFT) draft++;
            else if (r.getStatus() == PayrollStatus.VERIFIED) verified++;
            else if (r.getStatus() == PayrollStatus.PUBLISHED) published++;
            else if (r.getStatus() == PayrollStatus.EXEMPT) exempt++;

            // Flag anomalies
            if (r.getLopDays() != null && r.getLopDays() >= 3.0) {
                anomalies.add(r.getEmployeeName() + " (" + r.getEmployeeCode() + ") has " + r.getLopDays() + " LOP days deducted.");
            }
            if (r.getAdHocBonus() != null && r.getAdHocBonus().compareTo(BigDecimal.valueOf(10000)) > 0) {
                anomalies.add(r.getEmployeeName() + " has large ad-hoc bonus: ₹" + r.getAdHocBonus());
            }
            if (r.getTotalDeductions() != null && r.getTotalGrossPay() != null && r.getTotalDeductions().compareTo(r.getTotalGrossPay()) > 0) {
                anomalies.add(r.getEmployeeName() + " (" + r.getEmployeeCode() + ") deductions (₹" + r.getTotalDeductions() + ") exceed gross pay (₹" + r.getTotalGrossPay() + "). Net payout clamped at ₹0.");
            }
        }

        // Compare against prior month
        int monthNum = parseMonthNumber(month);
        YearMonth priorYm = YearMonth.of(year, monthNum).minusMonths(1);
        String priorMonthStr = priorYm.getMonth().name();
        int priorYear = priorYm.getYear();

        List<PayrollRecord> priorRecords = payrollRecordRepository.findByPayrollMonthIgnoreCaseAndPayrollYear(priorMonthStr, priorYear);
        BigDecimal priorNet = priorRecords.stream()
                .map(PayrollRecord::getNetPay)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Double variancePct = 0.0;
        if (priorNet.compareTo(BigDecimal.ZERO) > 0 && netTotal.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal diff = netTotal.subtract(priorNet);
            variancePct = diff.divide(priorNet, 4, RoundingMode.HALF_UP)
                    .multiply(BigDecimal.valueOf(100))
                    .doubleValue();
        }

        return PayrollSummaryDto.builder()
                .payrollMonth(month)
                .payrollYear(year)
                .totalHeadcount(records.size())
                .processedCount(draft + verified + published)
                .draftCount(draft)
                .verifiedCount(verified)
                .publishedCount(published)
                .exemptCount(exempt)
                .totalGrossOutflow(grossTotal)
                .totalDeductionsOutflow(deductionsTotal)
                .totalNetPayout(netTotal)
                .priorMonthNetPayout(priorNet)
                .variancePercentage(variancePct)
                .anomalies(anomalies)
                .build();
    }

    // =========================================================================
    // CALCULATION MATH CORE (BIGDECIMAL SCALE 2)
    // =========================================================================

    private boolean isEmployeeEligibleForPayrollMonth(Employee emp, YearMonth ym) {
        if (emp == null) return false;
        if (emp.getJoiningDate() != null && emp.getJoiningDate().isAfter(ym.atEndOfMonth())) {
            return false;
        }
        String status = emp.getStatus();
        if (status != null && ("TERMINATED".equalsIgnoreCase(status) || "INACTIVE".equalsIgnoreCase(status))) {
            return emp.getRelievingDate() != null && YearMonth.from(emp.getRelievingDate()).equals(ym);
        }
        return true;
    }

    private PayrollRecord calculatePayrollRecord(Employee emp, SalaryStructure struct, MonthlyPayrollInput input,
                                                 int daysInMonth, String month, Integer year) {
        return calculatePayrollRecord(emp, struct, input, daysInMonth, month, year, null, null);
    }

    private PayrollRecord calculatePayrollRecord(Employee emp, SalaryStructure struct, MonthlyPayrollInput input,
                                                 int daysInMonth, String month, Integer year,
                                                 PayrollRecord prefetchedRecord, BigDecimal prefetchedArrears) {
        int monthNum = parseMonthNumber(month);
        YearMonth targetYm = YearMonth.of(year, monthNum);
        int preJoiningDays = 0;
        if (emp.getJoiningDate() != null) {
            if (emp.getJoiningDate().getYear() == year && emp.getJoiningDate().getMonthValue() == monthNum) {
                preJoiningDays = Math.max(0, emp.getJoiningDate().getDayOfMonth() - 1);
            } else if (emp.getJoiningDate().isAfter(targetYm.atEndOfMonth())) {
                preJoiningDays = daysInMonth;
            }
        }

        int postExitDays = 0;
        if (emp.getRelievingDate() != null) {
            if (emp.getRelievingDate().getYear() == year && emp.getRelievingDate().getMonthValue() == monthNum) {
                postExitDays = Math.max(0, daysInMonth - emp.getRelievingDate().getDayOfMonth());
            } else if (emp.getRelievingDate().isBefore(targetYm.atDay(1))) {
                postExitDays = daysInMonth;
            }
        }

        double lopDays = input.getLopDays() != null ? Math.min(daysInMonth, Math.max(0.0, input.getLopDays())) : 0.0;
        double nonWorkingDays = Math.min(daysInMonth, preJoiningDays + postExitDays + lopDays);
        double paidDays = Math.max(0.0, daysInMonth - nonWorkingDays);
        double otHours = input.getOvertimeHours() != null ? Math.max(0.0, input.getOvertimeHours()) : 0.0;
        BigDecimal adHocBonus = input.getAdHocBonus() != null ? input.getAdHocBonus() : BigDecimal.ZERO;
        BigDecimal adHocDeduction = input.getAdHocDeduction() != null ? input.getAdHocDeduction() : BigDecimal.ZERO;

        BigDecimal totalFixedGross = struct.getTotalFixedGross();

        // 1. Per-Day Gross = Total Fixed Gross / Days in Month (scale 6 for division precision)
        BigDecimal perDayGross = totalFixedGross.divide(BigDecimal.valueOf(daysInMonth), 6, RoundingMode.HALF_UP);

        // 2. Pre-joining/post-exit and LOP Deductions (scale 2)
        BigDecimal prorationDeduction = perDayGross.multiply(BigDecimal.valueOf(preJoiningDays + postExitDays)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal lopAmount = perDayGross.multiply(BigDecimal.valueOf(lopDays)).setScale(2, RoundingMode.HALF_UP);

        // 3. Earned Fixed Gross = Exact difference to guarantee zero paisa rounding drift
        BigDecimal earnedFixedGross;
        if (preJoiningDays == 0 && postExitDays == 0 && lopDays == 0.0) {
            earnedFixedGross = totalFixedGross;
        } else if (paidDays <= 0.0) {
            earnedFixedGross = BigDecimal.ZERO;
        } else {
            earnedFixedGross = totalFixedGross.subtract(prorationDeduction).subtract(lopAmount).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        }

        // Pro-rata ratio for component breakdown with full precision
        BigDecimal proRataFactor = daysInMonth > 0 && paidDays > 0
                ? BigDecimal.valueOf(paidDays).divide(BigDecimal.valueOf(daysInMonth), 8, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        BigDecimal calcHra = struct.getHra().multiply(proRataFactor).setScale(2, RoundingMode.HALF_UP);
        BigDecimal calcConveyance = struct.getConveyanceAllowance().multiply(proRataFactor).setScale(2, RoundingMode.HALF_UP);
        BigDecimal calcMedical = struct.getMedicalAllowance().multiply(proRataFactor).setScale(2, RoundingMode.HALF_UP);
        BigDecimal calcSpecial = struct.getSpecialAllowance().multiply(proRataFactor).setScale(2, RoundingMode.HALF_UP);
        // Base is balanced so total components exactly equal earnedFixedGross
        BigDecimal otherComponentsSum = calcHra.add(calcConveyance).add(calcMedical).add(calcSpecial);
        BigDecimal calcBasic = earnedFixedGross.subtract(otherComponentsSum).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);

        // 4. Overtime calculation: (Per-Day Gross / 8 hrs) * 1.5 OT multiplier
        BigDecimal hourlyRate = perDayGross.divide(BigDecimal.valueOf(8), 6, RoundingMode.HALF_UP);
        BigDecimal otRate = hourlyRate.multiply(BigDecimal.valueOf(1.5));
        BigDecimal otAmount = otRate.multiply(BigDecimal.valueOf(otHours)).setScale(2, RoundingMode.HALF_UP);

        // 5. Arrears & Total Gross Pay = Earned Fixed Gross + Overtime + Ad-Hoc Bonus + Arrears
        BigDecimal inputArrears = input.getArrearsAmount() != null ? input.getArrearsAmount() : BigDecimal.ZERO;
        BigDecimal pendingArrears = BigDecimal.ZERO;
        if (arrearsService != null) {
            pendingArrears = prefetchedArrears != null
                    ? prefetchedArrears
                    : arrearsService.calculatePendingArrearsTotalForEmployee(emp.getId(), month, year);
        }
        BigDecimal arrears = inputArrears.max(pendingArrears);
        BigDecimal totalGross = earnedFixedGross.add(otAmount).add(adHocBonus).add(arrears).setScale(2, RoundingMode.HALF_UP);

        // 6. Statutory Deductions: Zeroed if paidDays == 0 and totalGross == 0 to avoid false liabilities
        BigDecimal calcPf = BigDecimal.ZERO;
        BigDecimal calcEsi = BigDecimal.ZERO;
        BigDecimal calcPt = BigDecimal.ZERO;
        if (paidDays > 0.0 || totalGross.compareTo(BigDecimal.ZERO) > 0) {
            calcPf = struct.getPfContribution() != null ? struct.getPfContribution().setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
            calcEsi = struct.getEsiContribution() != null ? struct.getEsiContribution().setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
            calcPt = struct.getProfessionalTax() != null ? struct.getProfessionalTax().setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
        }

        // 7. Income Tax (TDS) Calculation via Strategy Pattern
        TaxRegime regime = TaxRegime.NEW;
        if (input.getTaxRegime() != null && !input.getTaxRegime().isBlank()) {
            try { regime = TaxRegime.valueOf(input.getTaxRegime().toUpperCase()); } catch (Exception ignored) {}
        } else if (struct.getTaxRegime() != null && !struct.getTaxRegime().isBlank()) {
            try { regime = TaxRegime.valueOf(struct.getTaxRegime().toUpperCase()); } catch (Exception ignored) {}
        }

        TaxDeclarationDto declaration = TaxDeclarationDto.builder()
                .regime(regime)
                .section80C(input.getDeclared80C() != null ? input.getDeclared80C() : struct.getDeclared80C())
                .section80D(input.getDeclared80D() != null ? input.getDeclared80D() : struct.getDeclared80D())
                .monthlyTdsOverride(struct.getMonthlyTdsOverride())
                .build();

        BigDecimal calcTds;
        if (declaration.getMonthlyTdsOverride() != null && declaration.getMonthlyTdsOverride().compareTo(BigDecimal.ZERO) >= 0) {
            calcTds = declaration.getMonthlyTdsOverride().setScale(2, RoundingMode.HALF_UP);
        } else if (totalGross.compareTo(BigDecimal.ZERO) <= 0) {
            calcTds = BigDecimal.ZERO;
        } else {
            // Project annual taxable income on regular fixed gross + incremental tax on one-time payouts (OT, bonus, arrears)
            BigDecimal annualRegularTaxable = totalFixedGross.multiply(BigDecimal.valueOf(12));
            BigDecimal oneTimeTaxable = otAmount.add(adHocBonus).add(arrears);
            var taxStrategy = taxCalculatorFactory.getStrategy(regime);
            BigDecimal regularAnnualTax = taxStrategy.calculateAnnualTax(annualRegularTaxable, declaration);
            BigDecimal monthlyRegularTax = regularAnnualTax.divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP);
            BigDecimal incrementalTax = oneTimeTaxable.compareTo(BigDecimal.ZERO) > 0
                    ? taxStrategy.calculateAnnualTax(annualRegularTaxable.add(oneTimeTaxable), declaration)
                            .subtract(regularAnnualTax)
                            .max(BigDecimal.ZERO)
                            .setScale(2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
            calcTds = monthlyRegularTax.add(incrementalTax);
        }

        // 8. Total Deductions = Statutory + Ad-Hoc Deduction + TDS
        BigDecimal totalDeductions = calcPf.add(calcEsi).add(calcPt).add(adHocDeduction).add(calcTds).setScale(2, RoundingMode.HALF_UP);

        // 9. Net Take-Home Pay
        BigDecimal netPay = totalGross.subtract(totalDeductions).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);

        // Find existing record to preserve ID or create new
        PayrollRecord record = prefetchedRecord != null
                ? prefetchedRecord
                : payrollRecordRepository
                        .findByEmployeeIdAndPayrollMonthIgnoreCaseAndPayrollYear(emp.getId(), month, year)
                        .orElseGet(PayrollRecord::new);

        record.setEmployeeId(emp.getId());
        record.setEmployeeName(emp.getFirstName() + " " + emp.getLastName());
        record.setEmployeeCode(emp.getEmployeeCode());
        record.setDesignation(emp.getDesignation());
        record.setDepartment(emp.getDepartment());

        String bankAcc = emp.getBankAccountNumber();
        record.setBankAccountNumber((bankAcc != null && !bankAcc.isBlank()) ? bankAcc.trim() : null);

        record.setPayrollMonth(month);
        record.setPayrollYear(year);

        record.setTotalDaysInMonth(daysInMonth);
        record.setPaidDays(paidDays);
        record.setLopDays(lopDays);
        record.setOvertimeHours(otHours);

        record.setMasterFixedGross(totalFixedGross);
        record.setCalculatedBasic(calcBasic);
        record.setCalculatedHra(calcHra);
        record.setCalculatedConveyance(calcConveyance);
        record.setCalculatedMedical(calcMedical);
        record.setCalculatedSpecial(calcSpecial);
        record.setOvertimeAmount(otAmount);
        record.setAdHocBonus(adHocBonus);

        record.setCalculatedPf(calcPf);
        record.setCalculatedEsi(calcEsi);
        record.setCalculatedPt(calcPt);
        record.setLopDeductionAmount(lopAmount);
        record.setAdHocDeduction(adHocDeduction);

        record.setTotalGrossPay(totalGross);
        record.setTotalDeductions(totalDeductions);
        record.setNetPay(netPay);
        record.setArrearsAmount(arrears);
        record.setCalculatedTds(calcTds);
        record.setTaxRegime(regime.name());

        return record;
    }

    // =========================================================================
    // MAPPERS & UTILITIES
    // =========================================================================

    private SalaryStructureDto mapToSalaryStructureDto(SalaryStructure s, Employee emp) {
        return SalaryStructureDto.builder()
                .id(s.getId())
                .employeeId(s.getEmployeeId())
                .employeeName(emp != null ? emp.getFirstName() + " " + emp.getLastName() : "Employee #" + s.getEmployeeId())
                .employeeCode(emp != null ? emp.getEmployeeCode() : "")
                .department(emp != null ? emp.getDepartment() : "")
                .designation(emp != null ? emp.getDesignation() : "")
                .basicPay(s.getBasicPay())
                .hra(s.getHra())
                .conveyanceAllowance(s.getConveyanceAllowance())
                .medicalAllowance(s.getMedicalAllowance())
                .specialAllowance(s.getSpecialAllowance())
                .pfContribution(s.getPfContribution())
                .esiContribution(s.getEsiContribution())
                .professionalTax(s.getProfessionalTax())
                .taxRegime(s.getTaxRegime())
                .declared80C(s.getDeclared80C())
                .declared80D(s.getDeclared80D())
                .monthlyTdsOverride(s.getMonthlyTdsOverride())
                .effectiveDate(s.getEffectiveDate())
                .isActive(s.getIsActive())
                .totalFixedGross(s.getTotalFixedGross())
                .totalStatutoryDeductions(s.getTotalStatutoryDeductions())
                .netCtc(s.getNetCtc())
                .build();
    }

    private MonthlyPayrollInputDto mapToMonthlyPayrollInputDto(MonthlyPayrollInput i, Employee emp) {
        BigDecimal fixedGross = salaryStructureRepository.findByEmployeeIdAndIsActiveTrue(i.getEmployeeId())
                .map(SalaryStructure::getTotalFixedGross)
                .orElse(BigDecimal.valueOf(40000.0));
        return mapToMonthlyPayrollInputDto(i, emp, fixedGross);
    }

    private MonthlyPayrollInputDto mapToMonthlyPayrollInputDto(MonthlyPayrollInput i, Employee emp, BigDecimal fixedGross) {

        return MonthlyPayrollInputDto.builder()
                .id(i.getId())
                .employeeId(i.getEmployeeId())
                .employeeName(emp != null ? emp.getFirstName() + " " + emp.getLastName() : "Employee #" + i.getEmployeeId())
                .employeeCode(emp != null ? emp.getEmployeeCode() : "")
                .department(emp != null ? emp.getDepartment() : "")
                .fixedGross(fixedGross)
                .payrollMonth(i.getPayrollMonth())
                .payrollYear(i.getPayrollYear())
                .lopDays(i.getLopDays())
                .overtimeHours(i.getOvertimeHours())
                .adHocBonus(i.getAdHocBonus())
                .adHocDeduction(i.getAdHocDeduction())
                .arrearsAmount(i.getArrearsAmount())
                .taxRegime(i.getTaxRegime())
                .declared80C(i.getDeclared80C())
                .declared80D(i.getDeclared80D())
                .isLocked(i.getIsLocked())
                .isExempt(Boolean.TRUE.equals(i.getIsExempt()))
                .notes(i.getNotes())
                .build();
    }

    private PayrollRecordDto mapToPayrollRecordDto(PayrollRecord r) {
        return PayrollRecordDto.builder()
                .id(r.getId())
                .employeeId(r.getEmployeeId())
                .employeeName(r.getEmployeeName())
                .employeeCode(r.getEmployeeCode())
                .designation(r.getDesignation())
                .department(r.getDepartment())
                .bankAccountNumber(r.getBankAccountNumber())
                .payrollMonth(r.getPayrollMonth())
                .payrollYear(r.getPayrollYear())
                .totalDaysInMonth(r.getTotalDaysInMonth())
                .paidDays(r.getPaidDays())
                .lopDays(r.getLopDays())
                .overtimeHours(r.getOvertimeHours())
                .masterFixedGross(r.getMasterFixedGross())
                .calculatedBasic(r.getCalculatedBasic())
                .calculatedHra(r.getCalculatedHra())
                .calculatedConveyance(r.getCalculatedConveyance())
                .calculatedMedical(r.getCalculatedMedical())
                .calculatedSpecial(r.getCalculatedSpecial())
                .overtimeAmount(r.getOvertimeAmount())
                .adHocBonus(r.getAdHocBonus())
                .arrearsAmount(r.getArrearsAmount())
                .calculatedPf(r.getCalculatedPf())
                .calculatedEsi(r.getCalculatedEsi())
                .calculatedPt(r.getCalculatedPt())
                .lopDeductionAmount(r.getLopDeductionAmount())
                .adHocDeduction(r.getAdHocDeduction())
                .calculatedTds(r.getCalculatedTds())
                .taxRegime(r.getTaxRegime())
                .totalGrossPay(r.getTotalGrossPay())
                .totalDeductions(r.getTotalDeductions())
                .netPay(r.getNetPay())
                .status(r.getStatus())
                .processedAt(r.getProcessedAt())
                .publishedAt(r.getPublishedAt())
                .build();
    }

    private SalaryStructureDto createDefaultStructureDto(Employee emp) {
        BigDecimal basic = BigDecimal.valueOf(30000.0);
        BigDecimal hra = BigDecimal.valueOf(12000.0);
        BigDecimal conveyance = BigDecimal.valueOf(3000.0);
        BigDecimal medical = BigDecimal.valueOf(2500.0);
        BigDecimal special = BigDecimal.valueOf(2500.0);
        BigDecimal pf = BigDecimal.valueOf(1800.0);
        BigDecimal esi = BigDecimal.ZERO;
        BigDecimal pt = BigDecimal.valueOf(200.0);

        SalaryStructure s = SalaryStructure.builder()
                .employeeId(emp.getId())
                .basicPay(basic)
                .hra(hra)
                .conveyanceAllowance(conveyance)
                .medicalAllowance(medical)
                .specialAllowance(special)
                .pfContribution(pf)
                .esiContribution(esi)
                .professionalTax(pt)
                .effectiveDate(LocalDate.now().withDayOfMonth(1))
                .isActive(true)
                .build();

        return mapToSalaryStructureDto(s, emp);
    }

    private SalaryStructure createDefaultStructureEntity(Employee emp) {
        return salaryStructureRepository.save(SalaryStructure.builder()
                .employeeId(emp.getId())
                .basicPay(BigDecimal.valueOf(30000.0))
                .hra(BigDecimal.valueOf(12000.0))
                .conveyanceAllowance(BigDecimal.valueOf(3000.0))
                .medicalAllowance(BigDecimal.valueOf(2500.0))
                .specialAllowance(BigDecimal.valueOf(2500.0))
                .pfContribution(BigDecimal.valueOf(1800.0))
                .esiContribution(BigDecimal.ZERO)
                .professionalTax(BigDecimal.valueOf(200.0))
                .effectiveDate(LocalDate.now().withDayOfMonth(1))
                .isActive(true)
                .build());
    }

    @Transactional
    public void seedInitialPublishedPayslip(Long employeeId) {
        Employee emp = employeeRepository.findById(employeeId).orElse(null);
        if (emp == null) return;

        SalaryStructure struct = salaryStructureRepository.findByEmployeeIdAndIsActiveTrue(employeeId)
                .orElseGet(() -> createDefaultStructureEntity(emp));

        MonthlyPayrollInput input = monthlyPayrollInputRepository
                .findByEmployeeIdAndPayrollMonthIgnoreCaseAndPayrollYear(employeeId, "SEPTEMBER", 2026)
                .orElseGet(() -> monthlyPayrollInputRepository.save(MonthlyPayrollInput.builder()
                        .employeeId(employeeId)
                        .payrollMonth("SEPTEMBER")
                        .payrollYear(2026)
                        .lopDays(0.0)
                        .overtimeHours(0.0)
                        .adHocBonus(BigDecimal.ZERO)
                        .adHocDeduction(BigDecimal.ZERO)
                        .isLocked(true)
                        .build()));

        PayrollRecord record = calculatePayrollRecord(emp, struct, input, 30, "SEPTEMBER", 2026);
        record.setStatus(PayrollStatus.PUBLISHED);
        record.setProcessedAt(LocalDateTime.of(2026, 9, 28, 17, 30));
        record.setPublishedAt(LocalDateTime.of(2026, 9, 29, 9, 0));
        payrollRecordRepository.save(record);
    }

    public boolean isRecordOwner(Long employeeId, String email) {
        if (employeeId == null || email == null) return false;
        return employeeRepository.findById(employeeId)
                .map(emp -> email.equalsIgnoreCase(emp.getEmail()))
                .orElse(false);
    }

    private String normalizeMonth(String monthStr) {
        if (monthStr == null || monthStr.isBlank()) {
            return LocalDate.now().getMonth().name();
        }
        String clean = monthStr.trim().toUpperCase();
        try {
            int num = Integer.parseInt(clean);
            if (num < 1 || num > 12) {
                throw new IllegalArgumentException("Invalid month number: " + monthStr + ". Must be between 1 and 12.");
            }
            return Month.of(num).name();
        } catch (NumberFormatException e) {
            try {
                return Month.valueOf(clean).name();
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Invalid month name: " + monthStr + ". Expected valid month name (e.g., OCTOBER) or number (1-12).");
            }
        }
    }

    private int parseMonthNumber(String monthStr) {
        if (monthStr == null || monthStr.isBlank()) {
            return LocalDate.now().getMonthValue();
        }
        try {
            int num = Integer.parseInt(monthStr.trim());
            if (num >= 1 && num <= 12) {
                return num;
            }
            throw new IllegalArgumentException("Invalid month number: " + monthStr + ". Must be between 1 and 12.");
        } catch (NumberFormatException ignored) {}

        try {
            return Month.valueOf(monthStr.trim().toUpperCase()).getValue();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid month name: " + monthStr + ". Expected valid month name (e.g., OCTOBER) or number (1-12).");
        }
    }

    public void validatePayPeriodNotFuture(String monthStr, Integer year) {
        String month = normalizeMonth(monthStr);
        int monthNum = parseMonthNumber(month);
        int targetYear = (year != null && year > 0) ? year : LocalDate.now().getYear();
        YearMonth requestedYm = YearMonth.of(targetYear, monthNum);
        YearMonth currentYm = YearMonth.now();
        if (requestedYm.isAfter(currentYm)) {
            throw new IllegalArgumentException("Cannot process or modify payroll for future period: " + month + " " + targetYear + ". Current active period is " + currentYm.getMonth().name() + " " + currentYm.getYear() + ".");
        }
    }

    public void validatePayPeriodNotPublished(String monthStr, Integer year) {
        String month = normalizeMonth(monthStr);
        int targetYear = (year != null && year > 0) ? year : LocalDate.now().getYear();
        boolean isPublished = payrollRecordRepository
                .findByPayrollMonthIgnoreCaseAndPayrollYear(month, targetYear)
                .stream()
                .anyMatch(r -> r.getStatus() == PayrollStatus.PUBLISHED);
        if (isPublished) {
            throw new IllegalStateException("Pay cycle for " + month + " " + targetYear + " is PUBLISHED and permanently frozen for compliance. Modifications or recalculations are prohibited.");
        }
    }

    private double computePerDayLeaveFraction(LeaveRequest leave, LocalDate date) {
        if (leave.getStartDate() != null && leave.getStartDate().equals(leave.getEndDate())) {
            return leave.getTotalDays() != null ? Math.min(1.0, Math.max(0.0, leave.getTotalDays())) : 1.0;
        }
        if (date.equals(leave.getStartDate()) && isSessionMatch(leave.getStartSession(), "2", "SECOND", "AFTERNOON")) {
            return 0.5;
        }
        if (date.equals(leave.getEndDate()) && isSessionMatch(leave.getEndSession(), "1", "FIRST", "MORNING")) {
            return 0.5;
        }
        return 1.0;
    }

    private boolean isSessionMatch(String session, String... tokens) {
        if (session == null || session.isBlank()) return false;
        String upper = session.toUpperCase();
        for (String t : tokens) {
            if (upper.contains(t)) return true;
        }
        return false;
    }
}

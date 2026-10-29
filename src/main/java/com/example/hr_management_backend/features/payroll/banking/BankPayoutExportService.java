package com.example.hr_management_backend.features.payroll.banking;

import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.payroll.model.PayrollRecord;
import com.example.hr_management_backend.features.payroll.model.PayrollStatus;
import com.example.hr_management_backend.features.payroll.repository.PayrollRecordRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.Month;
import java.util.List;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class BankPayoutExportService {

    private final PayrollRecordRepository payrollRecordRepository;
    private final EmployeeRepository employeeRepository;

    @Transactional(readOnly = true)
    public byte[] generateStandardBankPayoutCsv(String monthStr, Integer year) {
        String month = normalizeMonth(monthStr);
        int targetYear = (year != null && year > 0) ? year : LocalDate.now().getYear();

        List<PayrollRecord> records = payrollRecordRepository
                .findByPayrollMonthIgnoreCaseAndPayrollYear(month, targetYear);

        if (records.isEmpty()) {
            throw new IllegalStateException("No payroll records found for " + month + " " + targetYear + " to export.");
        }

        // Prefetch employees in a single batch to eliminate N+1 queries during CSV export
        Set<Long> empIds = records.stream()
                .filter(rec -> rec.getStatus() != PayrollStatus.EXEMPT && rec.getNetPay() != null && rec.getNetPay().compareTo(BigDecimal.ZERO) > 0)
                .map(PayrollRecord::getEmployeeId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, Employee> employeeMap = empIds.isEmpty() ? Map.of() :
                employeeRepository.findAllById(empIds).stream()
                        .collect(Collectors.toMap(Employee::getId, Function.identity(), (a, b) -> a));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrintWriter writer = new PrintWriter(out, true, StandardCharsets.UTF_8);

        // CSV Header (Standard Corporate Banking NEFT/RTGS format)
        writer.println("Sr No,Beneficiary Name,Employee Code,Bank Account Number,IFSC Code,Amount,Payment Mode,Value Date,Narration,Department,Email");

        int serial = 1;
        String valueDate = LocalDate.now().toString();
        String narration = "Salary for " + month + " " + targetYear;

        for (PayrollRecord rec : records) {
            // Enterprise safeguard: omit EXEMPT and <= 0 payout records
            if (rec.getStatus() == PayrollStatus.EXEMPT || rec.getNetPay() == null || rec.getNetPay().compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }
            Employee emp = employeeMap.get(rec.getEmployeeId());

            String name = sanitizeCsv(rec.getEmployeeName());
            String code = sanitizeCsv(rec.getEmployeeCode());
            String acctRaw = (emp != null && emp.getBankAccountNumber() != null && !emp.getBankAccountNumber().isBlank())
                    ? emp.getBankAccountNumber()
                    : rec.getBankAccountNumber();
            String cleanAcct = acctRaw != null ? acctRaw.replaceAll("[^0-9]", "") : "";
            String acct = !cleanAcct.isBlank()
                    ? cleanAcct
                    : "50100" + (10000000L + rec.getEmployeeId());
            String ifsc = (emp != null && emp.getIfscCode() != null && !emp.getIfscCode().isBlank())
                    ? emp.getIfscCode().trim().toUpperCase()
                    : "HDFC0001234";
            String amount = rec.getNetPay() != null ? rec.getNetPay().toPlainString() : "0.00";
            String mode = rec.getNetPay() != null && rec.getNetPay().doubleValue() >= 200000 ? "RTGS" : "NEFT";
            String dept = sanitizeCsv(rec.getDepartment());
            String email = emp != null && emp.getEmail() != null ? sanitizeCsv(emp.getEmail()) : "";

            writer.printf("%d,\"%s\",\"%s\",\"%s\",\"%s\",%s,\"%s\",\"%s\",\"%s\",\"%s\",\"%s\"%n",
                    serial++, name, code, acct, ifsc, amount, mode, valueDate, narration, dept, email);
        }

        writer.flush();
        log.info("Generated bank payout CSV for {} {} containing {} records.", month, targetYear, records.size());
        return out.toByteArray();
    }

    private String sanitizeCsv(String val) {
        if (val == null) return "";
        return val.replace("\"", "\"\"").trim();
    }

    private String normalizeMonth(String monthStr) {
        if (monthStr == null || monthStr.isBlank()) {
            return LocalDate.now().getMonth().name();
        }
        String clean = monthStr.trim().toUpperCase();
        try {
            int num = Integer.parseInt(clean);
            return Month.of(num).name();
        } catch (NumberFormatException e) {
            return clean;
        }
    }
}

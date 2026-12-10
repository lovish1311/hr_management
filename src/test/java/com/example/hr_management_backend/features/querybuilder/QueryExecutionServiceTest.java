package com.example.hr_management_backend.features.querybuilder;

import com.example.hr_management_backend.features.querybuilder.compiler.QueryCompiler;
import com.example.hr_management_backend.features.querybuilder.dto.QueryRequestDto;
import com.example.hr_management_backend.features.querybuilder.service.QueryExecutionService;
import com.example.hr_management_backend.features.querybuilder.service.QueryMetadataService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

class QueryExecutionServiceTest {

    private QueryExecutionService executionService;
    private NamedParameterJdbcTemplate mockJdbc;

    @BeforeEach
    void setUp() {
        QueryMetadataService metadataService = new QueryMetadataService();
        QueryCompiler compiler = new QueryCompiler(metadataService);
        mockJdbc = Mockito.mock(NamedParameterJdbcTemplate.class);
        executionService = new QueryExecutionService(compiler, mockJdbc);
    }

    @Test
    @DisplayName("Should stream valid Excel XLSX binary with PK zip header")
    void testStreamXlsx() throws Exception {
        // Mock ResultSet with 1 sample row
        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(2);
            ResultSet rs = Mockito.mock(ResultSet.class);
            Mockito.when(rs.getObject("col_0")).thenReturn("EMP001");
            Mockito.when(rs.getObject("col_1")).thenReturn("Engineering");
            handler.processRow(rs);
            return null;
        }).when(mockJdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));

        QueryRequestDto req = QueryRequestDto.builder()
                .rootEntity("EMPLOYEE")
                .selectedFields(List.of("employee.code", "employee.department"))
                .build();

        ByteArrayOutputStream os = new ByteArrayOutputStream();
        executionService.streamExport(req, "XLSX", os);

        byte[] bytes = os.toByteArray();
        assertTrue(bytes.length > 100);
        // Valid ZIP / XLSX magic number: 0x50, 0x4B, 0x03, 0x04 ('P', 'K', 3, 4)
        assertEquals((byte) 0x50, bytes[0]);
        assertEquals((byte) 0x4B, bytes[1]);
        assertEquals((byte) 0x03, bytes[2]);
        assertEquals((byte) 0x04, bytes[3]);
    }

    @Test
    @DisplayName("Should stream CSV format with UTF-8 BOM and correct headers")
    void testStreamCsv() throws Exception {
        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(2);
            ResultSet rs = Mockito.mock(ResultSet.class);
            Mockito.when(rs.getObject("col_0")).thenReturn("EMP001");
            Mockito.when(rs.getObject("col_1")).thenReturn("Engineering");
            handler.processRow(rs);
            return null;
        }).when(mockJdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));

        QueryRequestDto req = QueryRequestDto.builder()
                .rootEntity("EMPLOYEE")
                .selectedFields(List.of("employee.code", "employee.department"))
                .build();

        ByteArrayOutputStream os = new ByteArrayOutputStream();
        executionService.streamExport(req, "CSV", os);

        String csvOutput = os.toString(StandardCharsets.UTF_8);
        assertTrue(csvOutput.startsWith("\ufeff")); // UTF-8 BOM
        assertTrue(csvOutput.contains("\"Employee Code\",\"Department\""));
        assertTrue(csvOutput.contains("\"EMP001\",\"Engineering\""));
    }

    @Test
    @DisplayName("Real H2 PostgreSQL-mode execution: DISTINCT count, LOP KPI, formula escaping, synchronous export auth")
    void testRealSqlExecutionDistinctCountLopKpiAndCsvFormulaSafety() throws Exception {
        var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:qb_real_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var realJdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
        realJdbc.execute("CREATE TABLE IF NOT EXISTS employees (id BIGINT PRIMARY KEY, employee_code VARCHAR(50), first_name VARCHAR(50), last_name VARCHAR(50), email VARCHAR(100), department VARCHAR(50), designation VARCHAR(50), status VARCHAR(30), employment_type VARCHAR(30), joining_date DATE, manager_id BIGINT)");
        realJdbc.execute("CREATE TABLE IF NOT EXISTS attendance (id BIGINT PRIMARY KEY, employee_id BIGINT, date DATE, status VARCHAR(30), total_working_minutes INT, check_in_time TIME, check_out_time TIME)");
        realJdbc.execute("CREATE TABLE IF NOT EXISTS leave_requests (id BIGINT PRIMARY KEY, employee_id BIGINT, leave_type VARCHAR(50), start_date DATE, end_date DATE, total_days DOUBLE, status VARCHAR(30))");
        realJdbc.execute("CREATE TABLE IF NOT EXISTS payroll_records (id VARCHAR(50) PRIMARY KEY, employee_id BIGINT, payroll_month VARCHAR(20), payroll_year INT, paid_days DOUBLE, lop_days DOUBLE, overtime_hours DOUBLE, total_gross_pay DECIMAL(12,2), calculated_pf DECIMAL(12,2), calculated_esi DECIMAL(12,2), total_deductions DECIMAL(12,2), net_pay DECIMAL(12,2), status VARCHAR(30))");
        realJdbc.execute("DELETE FROM payroll_records; DELETE FROM attendance; DELETE FROM employees;");

        realJdbc.update("INSERT INTO employees VALUES (1, 'E01', '=CMD()', 'Evil', 'e1@c.com', 'Engineering', 'Dev', 'ACTIVE', 'FULL_TIME', '2025-01-01', 99)");
        realJdbc.update("INSERT INTO attendance VALUES (10, 1, '2026-10-01', 'LATE', 480, '10:30:00', '19:00:00')");
        realJdbc.update("INSERT INTO attendance VALUES (11, 1, '2026-10-02', 'LATE', 480, '10:45:00', '19:00:00')");
        realJdbc.update("INSERT INTO payroll_records VALUES ('p1', 1, 'OCTOBER', 2026, 29.0, 2.0, 0.0, 50000.00, 1800.00, 0.00, 1800.00, 48200.00, 'PUBLISHED')");

        QueryMetadataService meta = new QueryMetadataService();
        QueryCompiler compiler = new QueryCompiler(meta);
        QueryExecutionService realService = new QueryExecutionService(compiler, new NamedParameterJdbcTemplate(ds));

        // 1. Filter by attendance.status=LATE with 2 LATE rows -> deduplicated to 1 employee in preview & count (even with sortBy!)
        QueryRequestDto lateEmpReq = QueryRequestDto.builder()
                .rootEntity("EMPLOYEE")
                .selectedFields(List.of("employee.code", "employee.fullName"))
                .filterGroup(com.example.hr_management_backend.features.querybuilder.dto.FilterGroupDto.builder()
                        .conjunction("AND")
                        .rules(List.of(com.example.hr_management_backend.features.querybuilder.dto.FilterRuleDto.builder()
                                .fieldId("attendance.status")
                                .operator("EQUALS")
                                .values(List.of("LATE"))
                                .build()))
                        .build())
                .sortBy("employee.department")
                .sortDirection("DESC")
                .build();

        var preview = realService.previewQuery(lateEmpReq);
        assertEquals(1L, preview.getTotalMatchingRecords());
        assertEquals(1, preview.getRows().size());
        assertEquals(1L, realService.countQuery(lateEmpReq).getEstimatedCount());

        // 2. Payroll KPI includes netPay + gross + lopDays
        QueryRequestDto payrollReq = QueryRequestDto.builder()
                .rootEntity("PAYROLL")
                .selectedFields(List.of("employee.code", "payroll.lopDays", "payroll.totalGrossEarnings", "payroll.netTakeHome"))
                .build();
        var payPreview = realService.previewQuery(payrollReq);
        assertEquals(2.0, payPreview.getKpiSummary().getTotalLopDays());
        assertEquals(0, new java.math.BigDecimal("48200.00").compareTo(payPreview.getKpiSummary().getSumNetTakeHome()));

        // 3. CSV formula injection prevention on fullName starting with '=' & invalid format rejection
        ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
        realService.streamExport(lateEmpReq, "CSV", csvOut);
        String csv = csvOut.toString(StandardCharsets.UTF_8);
        assertTrue(csv.contains("\"'=CMD() Evil\""), "Formula-like cell values must be escaped with leading apostrophe");
        assertThrows(IllegalArgumentException.class,
                () -> realService.writeExport(realService.compileExportQuery(lateEmpReq), "PDF", new ByteArrayOutputStream()));

        // 4. Controller synchronous compile check blocks manager export of PAYROLL before returning 200 stream
        var mgrPrincipal = com.example.hr_management_backend.core.security.UserPrincipal.builder()
                .id(99L).email("mgr@c.com").employeeId(99L)
                .authorities(List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_MANAGER")))
                .build();
        var auth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                mgrPrincipal, null, mgrPrincipal.getAuthorities());
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            var controller = new com.example.hr_management_backend.features.querybuilder.controller.QueryBuilderController(
                    meta, realService, null, null);
            assertThrows(org.springframework.security.access.AccessDeniedException.class,
                    () -> controller.exportQuery(payrollReq, "XLSX"),
                    "Unauthorized PAYROLL export must fail synchronously before 200 OK headers");
            assertFalse(controller.getMetadataCatalog(auth).getBody().getEntities()
                    .stream().anyMatch(e -> "PAYROLL".equals(e.getEntityId())));
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    @DisplayName("QueryTemplateService validates blank names, blocks cross-user private access, and grants Admin full list")
    void testQueryTemplateValidationAndAuthorization() {
        var repo = Mockito.mock(com.example.hr_management_backend.features.querybuilder.repository.QueryTemplateRepository.class);
        var tplService = new com.example.hr_management_backend.features.querybuilder.service.QueryTemplateService(
                repo, new com.fasterxml.jackson.databind.ObjectMapper());

        assertThrows(IllegalArgumentException.class, () -> tplService.createTemplate(
                com.example.hr_management_backend.features.querybuilder.dto.QueryTemplateDto.builder()
                        .name("  ").queryConfig(QueryRequestDto.builder().build()).build(), 1L));
        assertThrows(IllegalArgumentException.class, () -> tplService.createTemplate(
                com.example.hr_management_backend.features.querybuilder.dto.QueryTemplateDto.builder()
                        .name("Valid Name").queryConfig(null).build(), 1L));

        var privateTpl = com.example.hr_management_backend.features.querybuilder.model.QueryTemplate.builder()
                .id(5L).name("Admin Private").isPublic(false).createdByEmployeeId(null).queryConfigJson("{}").build();
        Mockito.when(repo.findById(5L)).thenReturn(java.util.Optional.of(privateTpl));
        Mockito.when(repo.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(privateTpl));

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> tplService.getTemplateById(5L, 22L, false));
        assertEquals(1, tplService.getAccessibleTemplates(null, true).size());
        assertDoesNotThrow(() -> tplService.getTemplateById(5L, null, true));
    }
}

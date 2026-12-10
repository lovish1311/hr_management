package com.example.hr_management_backend.features.querybuilder.compiler;

import com.example.hr_management_backend.features.querybuilder.dto.*;
import com.example.hr_management_backend.features.querybuilder.service.QueryMetadataService;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

@Component
@RequiredArgsConstructor
public class QueryCompiler {

    private final QueryMetadataService metadataService;

    @Data
    @Builder
    public static class CompiledQuery {
        private String selectSql;
        private String countSql;
        private MapSqlParameterSource parameters;
        private List<ColumnMetaDto> projectedColumns;
        private Map<String, String> sqlAliasToFieldIdMap;
    }

    public CompiledQuery compile(QueryRequestDto request) {
        return compile(request, 500);
    }

    public CompiledQuery compile(QueryRequestDto request, int maxPageSize) {
        if (request == null) {
            throw new IllegalArgumentException("Query request cannot be null");
        }
        String rootEntity = request.getRootEntity() != null ? request.getRootEntity().trim().toUpperCase() : "EMPLOYEE";
        if (!Set.of("EMPLOYEE", "ATTENDANCE", "LEAVES", "PAYROLL").contains(rootEntity)) {
            throw new IllegalArgumentException("Unsupported root entity: " + request.getRootEntity());
        }
        MapSqlParameterSource params = new MapSqlParameterSource();
        AtomicInteger paramIdx = new AtomicInteger(0);

        // 1. Identify all referenced fields & projected aliases to resolve required joins and fan-out risk
        Set<String> referencedAliases = new HashSet<>();
        Set<String> projectedAliases = new HashSet<>();
        List<String> selectedFieldIds = request.getSelectedFields();
        if (selectedFieldIds == null || selectedFieldIds.isEmpty()) {
            selectedFieldIds = List.of("employee.code", "employee.fullName", "employee.department", "employee.status");
        }

        for (String fId : selectedFieldIds) {
            QueryMetadataService.FieldDefinition def = metadataService.getField(fId);
            if (def != null) {
                referencedAliases.add(def.getTableAlias());
                projectedAliases.add(def.getTableAlias());
            }
        }

        collectAliasesFromGroup(request.getFilterGroup(), referencedAliases);

        if (request.getSortBy() != null) {
            QueryMetadataService.FieldDefinition sortDef = metadataService.getField(request.getSortBy());
            if (sortDef != null) {
                referencedAliases.add(sortDef.getTableAlias());
            }
        }

        // Security guard: enforce payroll column/entity authorization and manager row-level scoping
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        boolean canAccessPayroll = false;
        boolean isGlobalHrOrAdmin = false;
        boolean isManager = false;
        Long callerEmpId = null;

        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getName())) {
            for (org.springframework.security.core.GrantedAuthority ga : auth.getAuthorities()) {
                String a = ga.getAuthority();
                if ("ROLE_SUPER_ADMIN".equals(a) || "ROLE_ADMIN".equals(a) || "ROLE_HR".equals(a)) {
                    isGlobalHrOrAdmin = true;
                    canAccessPayroll = true;
                } else if ("PAYROLL_MANAGE".equals(a)) {
                    canAccessPayroll = true;
                } else if ("ROLE_MANAGER".equals(a)) {
                    isManager = true;
                }
            }
            if (auth.getPrincipal() instanceof com.example.hr_management_backend.core.security.UserPrincipal up) {
                callerEmpId = up.getEmployeeId();
            }
        }

        if (auth != null && auth.isAuthenticated() && !canAccessPayroll) {
            if ("PAYROLL".equalsIgnoreCase(rootEntity) || referencedAliases.contains("p")) {
                throw new org.springframework.security.access.AccessDeniedException(
                        "Access denied: payroll data requires HR, Admin, or PAYROLL_MANAGE authority");
            }
        }

        // 2. Build FROM and JOIN clauses
        StringBuilder fromBuilder = new StringBuilder();
        switch (rootEntity) {
            case "ATTENDANCE":
                fromBuilder.append("FROM attendance a JOIN employees e ON a.employee_id = e.id ");
                if (referencedAliases.contains("l")) fromBuilder.append("LEFT JOIN leave_requests l ON l.employee_id = e.id ");
                if (referencedAliases.contains("p")) fromBuilder.append("LEFT JOIN payroll_records p ON p.employee_id = e.id ");
                break;
            case "LEAVES":
                fromBuilder.append("FROM leave_requests l JOIN employees e ON l.employee_id = e.id ");
                if (referencedAliases.contains("a")) fromBuilder.append("LEFT JOIN attendance a ON a.employee_id = e.id ");
                if (referencedAliases.contains("p")) fromBuilder.append("LEFT JOIN payroll_records p ON p.employee_id = e.id ");
                break;
            case "PAYROLL":
                fromBuilder.append("FROM payroll_records p JOIN employees e ON p.employee_id = e.id ");
                if (referencedAliases.contains("a")) fromBuilder.append("LEFT JOIN attendance a ON a.employee_id = e.id ");
                if (referencedAliases.contains("l")) fromBuilder.append("LEFT JOIN leave_requests l ON l.employee_id = e.id ");
                break;
            case "EMPLOYEE":
            default:
                fromBuilder.append("FROM employees e ");
                if (referencedAliases.contains("a")) fromBuilder.append("LEFT JOIN attendance a ON a.employee_id = e.id ");
                if (referencedAliases.contains("l")) fromBuilder.append("LEFT JOIN leave_requests l ON l.employee_id = e.id ");
                if (referencedAliases.contains("p")) fromBuilder.append("LEFT JOIN payroll_records p ON p.employee_id = e.id ");
                break;
        }

        // 3. Projected Columns
        StringBuilder selectColsBuilder = new StringBuilder();
        List<ColumnMetaDto> projectedCols = new ArrayList<>();
        Map<String, String> sqlAliasToFieldIdMap = new HashMap<>();

        int colIdx = 0;
        for (String fId : selectedFieldIds) {
            QueryMetadataService.FieldDefinition def = metadataService.getField(fId);
            if (def == null) continue;

            String sqlAlias = "col_" + colIdx++;
            if (!selectColsBuilder.isEmpty()) {
                selectColsBuilder.append(", ");
            }
            selectColsBuilder.append(def.getSqlExpression()).append(" AS ").append(sqlAlias);

            String userAlias = (request.getColumnAliases() != null && request.getColumnAliases().containsKey(fId))
                    ? request.getColumnAliases().get(fId)
                    : def.getLabel();

            projectedCols.add(ColumnMetaDto.builder()
                    .fieldId(fId)
                    .label(userAlias)
                    .dataType(def.getDataType())
                    .build());

            sqlAliasToFieldIdMap.put(sqlAlias, fId);
        }

        if (selectColsBuilder.isEmpty()) {
            selectColsBuilder.append("e.id AS col_0");
            sqlAliasToFieldIdMap.put("col_0", "employee.id");
        }

        // Identify primary key and 1:N fan-out risk (exclude the root table's own alias!)
        String rootPk;
        String rootOwnAlias;
        switch (rootEntity) {
            case "ATTENDANCE":
                rootPk = "a.id";
                rootOwnAlias = "a";
                break;
            case "LEAVES":
                rootPk = "l.id";
                rootOwnAlias = "l";
                break;
            case "PAYROLL":
                rootPk = "p.id";
                rootOwnAlias = "p";
                break;
            case "EMPLOYEE":
            default:
                rootPk = "e.id";
                rootOwnAlias = "e";
                break;
        }

        int otherChildJoins = 0;
        boolean hasFilterOnlyChildJoin = false;
        for (String childAlias : List.of("a", "l", "p")) {
            if (!childAlias.equals(rootOwnAlias) && referencedAliases.contains(childAlias)) {
                otherChildJoins++;
                if (!projectedAliases.contains(childAlias)) {
                    hasFilterOnlyChildJoin = true;
                }
            }
        }

        // Enforce DISTINCT when multiple 1:N child tables are joined (Cartesian fan-out) or when
        // a 1:N child table is joined purely for filtering/sorting without projecting child columns.
        boolean requiresDistinct = otherChildJoins > 1 || hasFilterOnlyChildJoin;

        // 4. WHERE Clause compiled from AST FilterGroup
        String whereClause = compileFilterGroup(request.getFilterGroup(), params, paramIdx);
        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getName()) && !isGlobalHrOrAdmin) {
            if (callerEmpId == null) {
                throw new org.springframework.security.access.AccessDeniedException(
                        "Access denied: unable to resolve authenticated employee scope for query execution.");
            }
            String rowScope;
            if (isManager) {
                rowScope = "(e.manager_id = :_callerManagerId OR e.id = :_callerManagerId)";
                params.addValue("_callerManagerId", callerEmpId);
            } else {
                rowScope = "e.id = :_callerEmployeeId";
                params.addValue("_callerEmployeeId", callerEmpId);
            }
            whereClause = (whereClause != null && !whereClause.isBlank())
                    ? "(" + whereClause + ") AND " + rowScope
                    : rowScope;
        }
        String wherePart = (whereClause != null && !whereClause.isBlank()) ? "WHERE " + whereClause : "";

        // 5. ORDER BY Clause (Guarded for PostgreSQL SELECT DISTINCT compatibility)
        if (requiresDistinct) {
            selectColsBuilder.append(", ").append(rootPk).append(" AS _root_pk");
        }
        String sortPart;
        if (request.getSortBy() != null) {
            QueryMetadataService.FieldDefinition sortDef = metadataService.getField(request.getSortBy());
            if (sortDef != null) {
                String dir = "DESC".equalsIgnoreCase(request.getSortDirection()) ? "DESC" : "ASC";
                if (requiresDistinct && !selectedFieldIds.contains(request.getSortBy())) {
                    selectColsBuilder.append(", ").append(sortDef.getSqlExpression()).append(" AS sort_col");
                }
                sortPart = "ORDER BY " + sortDef.getSqlExpression() + " " + dir + " NULLS LAST, " + rootPk + " ASC";
            } else {
                sortPart = "ORDER BY " + rootPk + " ASC";
            }
        } else {
            sortPart = "ORDER BY " + rootPk + " ASC";
        }

        // 6. Assemble Full Queries
        int page = (request.getPage() != null && request.getPage() >= 0) ? request.getPage() : 0;
        int rawPageSize = (request.getPageSize() != null && request.getPageSize() > 0) ? request.getPageSize() : 50;
        int effectiveMax = maxPageSize > 0 ? maxPageSize : 500;
        int pageSize = Math.min(rawPageSize, effectiveMax);

        String distinctPrefix = requiresDistinct ? "DISTINCT " : "";
        String selectSql = String.format("SELECT %s%s %s %s %s LIMIT :limit OFFSET :offset",
                distinctPrefix, selectColsBuilder, fromBuilder, wherePart, sortPart);

        String countSql = requiresDistinct
                ? String.format("SELECT COUNT(DISTINCT %s) %s %s", rootPk, fromBuilder, wherePart)
                : String.format("SELECT COUNT(*) %s %s", fromBuilder, wherePart);

        long offset = (long) page * pageSize;
        params.addValue("limit", pageSize);
        params.addValue("offset", offset);

        return CompiledQuery.builder()
                .selectSql(selectSql)
                .countSql(countSql)
                .parameters(params)
                .projectedColumns(projectedCols)
                .sqlAliasToFieldIdMap(sqlAliasToFieldIdMap)
                .build();
    }

    private void collectAliasesFromGroup(FilterGroupDto group, Set<String> target) {
        if (group == null) return;
        if (group.getRules() != null) {
            for (FilterRuleDto rule : group.getRules()) {
                QueryMetadataService.FieldDefinition def = metadataService.getField(rule.getFieldId());
                if (def != null) {
                    target.add(def.getTableAlias());
                }
            }
        }
        if (group.getSubGroups() != null) {
            for (FilterGroupDto sub : group.getSubGroups()) {
                collectAliasesFromGroup(sub, target);
            }
        }
    }

    private String compileFilterGroup(FilterGroupDto group, MapSqlParameterSource params, AtomicInteger paramIdx) {
        if (group == null) return null;

        String conj = "OR".equalsIgnoreCase(group.getConjunction()) ? " OR " : " AND ";
        List<String> conditions = new ArrayList<>();

        if (group.getRules() != null) {
            for (FilterRuleDto rule : group.getRules()) {
                String cond = compileRule(rule, params, paramIdx);
                if (cond != null && !cond.isBlank()) {
                    conditions.add(cond);
                }
            }
        }

        if (group.getSubGroups() != null) {
            for (FilterGroupDto sub : group.getSubGroups()) {
                String subCond = compileFilterGroup(sub, params, paramIdx);
                if (subCond != null && !subCond.isBlank()) {
                    conditions.add("(" + subCond + ")");
                }
            }
        }

        if (conditions.isEmpty()) return null;
        return String.join(conj, conditions);
    }

    private String compileRule(FilterRuleDto rule, MapSqlParameterSource params, AtomicInteger paramIdx) {
        if (rule == null || rule.getFieldId() == null) return null;
        QueryMetadataService.FieldDefinition def = metadataService.getField(rule.getFieldId());
        if (def == null) return null;

        String expr = def.getSqlExpression();
        String op = rule.getOperator() != null ? rule.getOperator().toUpperCase() : "EQUALS";
        List<String> vals = rule.getValues() != null ? rule.getValues() : Collections.emptyList();

        switch (op) {
            case "IS_NULL":
                return expr + " IS NULL";
            case "IS_NOT_NULL":
                return expr + " IS NOT NULL";
            case "EQUALS": {
                if (vals.isEmpty() || vals.get(0) == null || vals.get(0).isBlank()) return null;
                String pName = "p_" + paramIdx.incrementAndGet();
                params.addValue(pName, bindTypedValue(vals.get(0), def.getDataType()));
                if ("STRING".equals(def.getDataType()) || "ENUM".equals(def.getDataType())) {
                    return "LOWER(" + expr + "::text) = LOWER(:" + pName + ")";
                }
                return expr + " = :" + pName;
            }
            case "NOT_EQUALS": {
                if (vals.isEmpty() || vals.get(0) == null || vals.get(0).isBlank()) return null;
                String pName = "p_" + paramIdx.incrementAndGet();
                params.addValue(pName, bindTypedValue(vals.get(0), def.getDataType()));
                if ("STRING".equals(def.getDataType()) || "ENUM".equals(def.getDataType())) {
                    return "(" + expr + " IS NULL OR LOWER(" + expr + "::text) != LOWER(:" + pName + "))";
                }
                return "(" + expr + " IS NULL OR " + expr + " != :" + pName + ")";
            }
            case "CONTAINS": {
                if (vals.isEmpty() || vals.get(0) == null || vals.get(0).isBlank()) return null;
                String pName = "p_" + paramIdx.incrementAndGet();
                params.addValue(pName, "%" + vals.get(0).trim() + "%");
                return expr + "::text ILIKE :" + pName;
            }
            case "STARTS_WITH": {
                if (vals.isEmpty() || vals.get(0) == null || vals.get(0).isBlank()) return null;
                String pName = "p_" + paramIdx.incrementAndGet();
                params.addValue(pName, vals.get(0).trim() + "%");
                return expr + "::text ILIKE :" + pName;
            }
            case "ENDS_WITH": {
                if (vals.isEmpty() || vals.get(0) == null || vals.get(0).isBlank()) return null;
                String pName = "p_" + paramIdx.incrementAndGet();
                params.addValue(pName, "%" + vals.get(0).trim());
                return expr + "::text ILIKE :" + pName;
            }
            case "GREATER_THAN":
            case "AFTER": {
                if (vals.isEmpty() || vals.get(0) == null || vals.get(0).isBlank()) return null;
                String pName = "p_" + paramIdx.incrementAndGet();
                params.addValue(pName, bindTypedValue(vals.get(0), def.getDataType()));
                return expr + " > :" + pName;
            }
            case "LESS_THAN":
            case "BEFORE": {
                if (vals.isEmpty() || vals.get(0) == null || vals.get(0).isBlank()) return null;
                String pName = "p_" + paramIdx.incrementAndGet();
                params.addValue(pName, bindTypedValue(vals.get(0), def.getDataType()));
                return expr + " < :" + pName;
            }
            case "BETWEEN": {
                if (vals.size() < 2 || vals.get(0) == null || vals.get(0).isBlank()
                        || vals.get(1) == null || vals.get(1).isBlank()) return null;
                String pFrom = "p_" + paramIdx.incrementAndGet();
                String pTo = "p_" + paramIdx.incrementAndGet();
                params.addValue(pFrom, bindTypedValue(vals.get(0), def.getDataType()));
                params.addValue(pTo, bindTypedValue(vals.get(1), def.getDataType()));
                return expr + " BETWEEN :" + pFrom + " AND :" + pTo;
            }
            case "IN": {
                if (vals.isEmpty()) return null;
                String pName = "p_" + paramIdx.incrementAndGet();
                List<Object> typedList = new ArrayList<>();
                boolean isTextual = "STRING".equals(def.getDataType()) || "ENUM".equals(def.getDataType());
                for (String v : vals) {
                    if (v != null && !v.isBlank()) {
                        Object bound = bindTypedValue(v, def.getDataType());
                        if (isTextual && bound instanceof String) {
                            typedList.add(((String) bound).toLowerCase().trim());
                        } else {
                            typedList.add(bound);
                        }
                    }
                }
                if (typedList.isEmpty()) return null;
                params.addValue(pName, typedList);
                if (isTextual) {
                    return "LOWER(" + expr + "::text) IN (:" + pName + ")";
                }
                return expr + " IN (:" + pName + ")";
            }
            default:
                return null;
        }
    }

    private Object bindTypedValue(String raw, String dataType) {
        if (raw == null) return null;
        String val = raw.trim();
        try {
            switch (dataType) {
                case "NUMBER":
                    return Double.parseDouble(val);
                case "DATE":
                    return LocalDate.parse(val);
                default:
                    return val;
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid " + dataType + " filter value: '" + raw + "'", e);
        }
    }
}

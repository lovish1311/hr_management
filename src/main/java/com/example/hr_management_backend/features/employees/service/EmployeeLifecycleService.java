package com.example.hr_management_backend.features.employees.service;

import com.example.hr_management_backend.features.employees.dto.EmployeeDetailDto;
import com.example.hr_management_backend.features.employees.dto.lifecycle.*;

public interface EmployeeLifecycleService {

    EmployeeDetailDto confirmProbation(Long employeeId, ConfirmProbationRequest req, String actorEmail);

    EmployeeDetailDto extendProbation(Long employeeId, ExtendProbationRequest req, String actorEmail);

    EmployeeDetailDto relieveEmployee(Long employeeId, RelieveEmployeeRequest req, String actorEmail);

    EmployeeDetailDto initiateResignation(Long employeeId, InitiateResignationRequest req, String actorEmail);

    EmployeeDetailDto extendNotice(Long employeeId, ExtendNoticeRequest req, String actorEmail);

    EmployeeDetailDto retractResignation(Long employeeId, RetractResignationRequest req, String actorEmail);

    LifecycleAuditSummaryDto getLifecycleAuditSummary();
}

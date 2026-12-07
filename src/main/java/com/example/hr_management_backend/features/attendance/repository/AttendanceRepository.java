package com.example.hr_management_backend.features.attendance.repository;

import com.example.hr_management_backend.features.attendance.model.Attendance;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public interface AttendanceRepository extends JpaRepository<Attendance, Long> {
    List<Attendance> findByEmployeeId(Long employeeId);
    Optional<Attendance> findByEmployeeIdAndDate(Long employeeId, LocalDate date);
    List<Attendance> findByEmployeeIdInAndDate(List<Long> employeeIds, LocalDate date);
    List<Attendance> findByEmployeeIdAndDateBetween(Long employeeId, LocalDate startDate, LocalDate endDate);
    List<Attendance> findByDateBetween(LocalDate startDate, LocalDate endDate);
    List<Attendance> findByDate(LocalDate date);
    long countByDateAndStatus(LocalDate date, String status);

    @org.springframework.data.jpa.repository.Query("SELECT COUNT(DISTINCT a.employeeId) FROM Attendance a WHERE a.date = :date " +
            "AND (a.status IN ('PRESENT', 'LATE', 'PRESENT (WFH)', 'HALF_DAY') " +
            "OR (a.status = 'HALF_DAY_LEAVE' AND a.checkInTime IS NOT NULL))")
    long countPresentOnDate(@org.springframework.data.repository.query.Param("date") LocalDate date);
}


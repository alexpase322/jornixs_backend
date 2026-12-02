package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.W4Data;
import com.apv.chronotrack.exception.BusinessRuleException;
import com.apv.chronotrack.exception.ResourceNotFoundException;
import com.apv.chronotrack.exception.UnauthorizedException;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.repository.UserRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

/** Reads and saves the Form W-4 answers of W-2 employees. */
@Service
@RequiredArgsConstructor
public class W4Service {

    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;

    /** "First M. Last" as it should appear on pay stubs and reports. */
    public static String fullName(W4Data w4) {
        StringBuilder name = new StringBuilder(w4.getFirstName().trim());
        if (w4.getMiddleInitial() != null && !w4.getMiddleInitial().isBlank()) {
            name.append(' ').append(w4.getMiddleInitial().trim().toUpperCase()).append('.');
        }
        return name.append(' ').append(w4.getLastName().trim()).toString();
    }

    /** The W-4 on file, or null when the employee has not submitted one. */
    public W4Data read(User user) {
        if (user.getW4Data() == null || user.getW4Data().isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(user.getW4Data(), W4Data.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored W-4 data could not be read for user " + user.getId(), e);
        }
    }

    @Transactional(readOnly = true)
    public W4Data getOwn(User principal) {
        return read(fresh(principal.getId()));
    }

    @Transactional
    public W4Data updateOwn(User principal, W4Data w4) {
        User employee = fresh(principal.getId());
        save(employee, w4);
        auditService.logAction(employee, employee.getCompany(), "W4_UPDATED", User.class.getSimpleName(),
                employee.getId(), "Employee updated their Form W-4.");
        return w4;
    }

    @Transactional(readOnly = true)
    public W4Data getForWorker(Long workerId, User admin) {
        return read(workerOf(workerId, admin));
    }

    @Transactional
    public W4Data updateForWorker(Long workerId, W4Data w4, User admin) {
        User employee = workerOf(workerId, admin);
        save(employee, w4);
        auditService.logAction(admin, employee.getCompany(), "W4_UPDATED", User.class.getSimpleName(),
                employee.getId(), "Administrator entered the Form W-4 of " + employee.getFullName() + ".");
        return w4;
    }

    private void save(User employee, W4Data w4) {
        if (!employee.isW2Employee()) {
            throw new BusinessRuleException("Form W-4 only applies to W-2 employees.");
        }
        w4.setSignedDate(LocalDate.now().toString());
        try {
            employee.setW4Data(objectMapper.writeValueAsString(w4));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("W-4 data could not be saved", e);
        }
        employee.setFullName(fullName(w4));
        userRepository.save(employee);
    }

    private User fresh(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found."));
    }

    private User workerOf(Long workerId, User admin) {
        User worker = userRepository.findById(workerId)
                .orElseThrow(() -> new ResourceNotFoundException("Worker not found with ID: " + workerId));
        if (!worker.getCompany().getId().equals(admin.getCompany().getId())) {
            throw new UnauthorizedException("Access denied: this worker belongs to another company.");
        }
        return worker;
    }
}

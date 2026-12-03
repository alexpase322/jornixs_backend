package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.PayAdjustmentDto;
import com.apv.chronotrack.exception.BusinessRuleException;
import com.apv.chronotrack.exception.ResourceNotFoundException;
import com.apv.chronotrack.models.AdjustmentType;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.PayAdjustment;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkerType;
import com.apv.chronotrack.repository.PayAdjustmentRepository;
import com.apv.chronotrack.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Other income (tips, a bonus) and deductions (an advance, a uniform) for 1099 contractors.
 * They are added to and taken off the pay in the payroll reports of the period they fall in.
 */
@Service
@RequiredArgsConstructor
public class PayAdjustmentService {

    private final PayAdjustmentRepository adjustmentRepository;
    private final UserRepository userRepository;
    private final AuditService auditService;

    /** Other income and deductions of a worker over a period. */
    public record Totals(BigDecimal otherEarnings, BigDecimal deductions) {
        public static final Totals NONE = new Totals(BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2));
    }

    @Transactional(readOnly = true)
    public List<PayAdjustmentDto> list(User admin, LocalDate start, LocalDate end, Long workerId) {
        Company company = fresh(admin).getCompany();
        return adjustmentRepository.findByCompanyAndDateBetween(company, start, end).stream()
                .filter(adjustment -> workerId == null || adjustment.getUser().getId().equals(workerId))
                .map(PayAdjustmentService::toDto)
                .toList();
    }

    @Transactional
    public PayAdjustmentDto create(User admin, PayAdjustmentDto request) {
        User freshAdmin = fresh(admin);
        Company company = freshAdmin.getCompany();
        User worker = userRepository.findById(request.getWorkerId())
                .filter(candidate -> candidate.getCompany().getId().equals(company.getId()))
                .filter(candidate -> candidate.getRole().getRoleName() == RoleName.ROLE_TRABAJADOR)
                .orElseThrow(() -> new ResourceNotFoundException("Worker not found."));
        if (worker.getEffectiveWorkerType() != WorkerType.CONTRACTOR_1099) {
            throw new BusinessRuleException("For W-2 employees, other earnings and deductions are entered when you run the W-2 payroll.");
        }

        PayAdjustment adjustment = new PayAdjustment();
        adjustment.setCompany(company);
        adjustment.setUser(worker);
        adjustment.setDate(request.getDate());
        adjustment.setType(request.getType());
        adjustment.setDescription(request.getDescription().trim());
        adjustment.setAmount(request.getAmount().setScale(2, RoundingMode.HALF_UP));
        adjustment.setCreatedBy(freshAdmin.getEmail());
        PayAdjustment saved = adjustmentRepository.save(adjustment);

        auditService.logAction(freshAdmin, company, "PAY_ADJUSTMENT_ADDED", PayAdjustment.class.getSimpleName(), saved.getId(),
                saved.getType() + " of $" + saved.getAmount() + " for worker " + worker.getId() + " on " + saved.getDate());
        return toDto(saved);
    }

    @Transactional
    public void delete(User admin, Long adjustmentId) {
        User freshAdmin = fresh(admin);
        PayAdjustment adjustment = adjustmentRepository.findById(adjustmentId)
                .filter(candidate -> candidate.getCompany().getId().equals(freshAdmin.getCompany().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Adjustment not found."));
        adjustmentRepository.delete(adjustment);
        auditService.logAction(freshAdmin, freshAdmin.getCompany(), "PAY_ADJUSTMENT_DELETED", PayAdjustment.class.getSimpleName(),
                adjustmentId, adjustment.getType() + " of $" + adjustment.getAmount() + " on " + adjustment.getDate());
    }

    /** Totals by worker id for the adjustments dated inside the period. */
    @Transactional(readOnly = true)
    public Map<Long, Totals> totalsByWorker(Company company, LocalDate start, LocalDate end) {
        return adjustmentRepository.findByCompanyAndDateBetween(company, start, end).stream()
                .collect(Collectors.groupingBy(adjustment -> adjustment.getUser().getId(),
                        Collectors.collectingAndThen(Collectors.toList(), PayAdjustmentService::totalsOf)));
    }

    /** The adjustments of one worker dated inside the period, oldest first. */
    @Transactional(readOnly = true)
    public List<PayAdjustmentDto> forWorker(User worker, LocalDate start, LocalDate end) {
        return adjustmentRepository.findByCompanyAndDateBetween(worker.getCompany(), start, end).stream()
                .filter(adjustment -> adjustment.getUser().getId().equals(worker.getId()))
                .map(PayAdjustmentService::toDto)
                .toList();
    }

    public static Totals totalsOf(List<PayAdjustment> adjustments) {
        BigDecimal earnings = BigDecimal.ZERO;
        BigDecimal deductions = BigDecimal.ZERO;
        for (PayAdjustment adjustment : adjustments) {
            if (adjustment.getType() == AdjustmentType.EARNING) {
                earnings = earnings.add(adjustment.getAmount());
            } else {
                deductions = deductions.add(adjustment.getAmount());
            }
        }
        return new Totals(earnings.setScale(2, RoundingMode.HALF_UP), deductions.setScale(2, RoundingMode.HALF_UP));
    }

    private static PayAdjustmentDto toDto(PayAdjustment adjustment) {
        User worker = adjustment.getUser();
        return PayAdjustmentDto.builder()
                .id(adjustment.getId())
                .workerId(worker.getId())
                .workerName(worker.getFullName() != null && !worker.getFullName().isBlank() ? worker.getFullName() : worker.getEmail())
                .date(adjustment.getDate())
                .type(adjustment.getType())
                .description(adjustment.getDescription())
                .amount(adjustment.getAmount())
                .build();
    }

    private User fresh(User user) {
        return userRepository.findById(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found."));
    }
}

package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.LunchPolicyDto;
import com.apv.chronotrack.DTO.LunchSettingsDto;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.LunchPolicy;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.payroll.WorkedTime;
import com.apv.chronotrack.repository.LunchPolicyRepository;
import com.apv.chronotrack.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

/**
 * The lunch break a company takes off each work day.
 *
 * <p>A rule has a start date. Setting a new rule adds a row instead of changing the old one, so
 * days worked under the old rule keep their hours.
 */
@Service
@RequiredArgsConstructor
public class LunchPolicyService {

    private static final BigDecimal SIXTY = BigDecimal.valueOf(60);

    private final LunchPolicyRepository policyRepository;
    private final UserRepository userRepository;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public LunchSettingsDto getSettings(User caller) {
        Company company = companyOf(caller);
        List<LunchPolicy> policies = policyRepository.findByCompanyOrderByEffectiveFromAscIdAsc(company);
        LunchPolicy inForce = inForceOn(CompanyTime.today(company, Clock.systemUTC()), policies);
        List<LunchPolicyDto> history = policies.stream()
                .sorted(Comparator.comparing(LunchPolicy::getEffectiveFrom).reversed())
                .map(policy -> toDto(policy, policy == inForce))
                .toList();
        return LunchSettingsDto.builder()
                .current(inForce != null ? toDto(inForce, true) : null)
                .history(history)
                .build();
    }

    /** Adds a rule from a date on. A rule that already starts on that date is replaced. */
    @Transactional
    public LunchSettingsDto setPolicy(User admin, LunchPolicyDto request) {
        User freshAdmin = fresh(admin);
        Company company = freshAdmin.getCompany();

        int minShiftMinutes = request.getMinShiftHours().multiply(SIXTY).setScale(0, RoundingMode.HALF_UP).intValueExact();
        LunchPolicy policy = policyRepository.findByCompanyAndEffectiveFrom(company, request.getEffectiveFrom())
                .orElseGet(LunchPolicy::new);
        policy.setCompany(company);
        policy.setEffectiveFrom(request.getEffectiveFrom());
        policy.setLunchMinutes(request.getLunchMinutes());
        policy.setMinShiftMinutes(minShiftMinutes);
        policy.setCreatedAt(LocalDateTime.now());
        policy.setCreatedBy(freshAdmin.getEmail());
        LunchPolicy saved = policyRepository.save(policy);

        auditService.logAction(freshAdmin, company, "LUNCH_POLICY_SET", LunchPolicy.class.getSimpleName(), saved.getId(),
                saved.getLunchMinutes() + " min from " + saved.getEffectiveFrom()
                        + ", work days of " + saved.getMinShiftMinutes() + " min or more");
        return getSettings(freshAdmin);
    }

    private static LunchPolicy inForceOn(LocalDate date, List<LunchPolicy> policies) {
        List<WorkedTime.Rule> rules = policies.stream().map(PayrollCalculationService::toRule).toList();
        WorkedTime.Rule rule = WorkedTime.ruleFor(date, rules);
        if (rule == null) {
            return null;
        }
        // The rule list is in the same order as the policies, and ruleFor keeps the last match
        LunchPolicy match = null;
        for (LunchPolicy policy : policies) {
            if (policy.getEffectiveFrom().equals(rule.effectiveFrom())) {
                match = policy;
            }
        }
        return match;
    }

    private static LunchPolicyDto toDto(LunchPolicy policy, boolean current) {
        return LunchPolicyDto.builder()
                .id(policy.getId())
                .effectiveFrom(policy.getEffectiveFrom())
                .lunchMinutes(policy.getLunchMinutes())
                .minShiftHours(BigDecimal.valueOf(policy.getMinShiftMinutes()).divide(SIXTY, 2, RoundingMode.HALF_UP))
                .current(current)
                .build();
    }

    private User fresh(User user) {
        return userRepository.findById(user.getId())
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
    }

    private Company companyOf(User user) {
        return fresh(user).getCompany();
    }
}

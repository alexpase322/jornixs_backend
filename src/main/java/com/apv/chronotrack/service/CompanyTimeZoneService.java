package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.TimeZoneDto;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneId;
import java.util.Objects;

/** The time zone the company's days and weeks are counted in. */
@Service
@RequiredArgsConstructor
public class CompanyTimeZoneService {

    private final CompanyRepository companyRepository;
    private final UserRepository userRepository;
    private final ShiftLookup shiftLookup;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public TimeZoneDto get(User admin) {
        return new TimeZoneDto(fresh(admin).getCompany().getTimeZone());
    }

    @Transactional
    public TimeZoneDto set(User admin, TimeZoneDto request) {
        String timeZone = request.timeZone();
        if (timeZone != null && !ZoneId.getAvailableZoneIds().contains(timeZone)) {
            throw new IllegalArgumentException("Unknown time zone.");
        }
        User freshAdmin = fresh(admin);
        Company company = companyRepository.findByIdForUpdate(freshAdmin.getCompany().getId()).orElseThrow();
        String previous = company.getTimeZone();
        if (!Objects.equals(previous, timeZone)) {
            company.setTimeZone(timeZone);
            // Only the first time: days before it keep counting in UTC
            if (timeZone != null && company.getTimeZoneSince() == null) {
                company.setTimeZoneSince(shiftLookup.now());
            }
            companyRepository.save(company);
            auditService.logAction(freshAdmin, company, "TIME_ZONE_SET", Company.class.getSimpleName(), company.getId(),
                    "Time zone changed from " + previous + " to " + timeZone);
        }
        return new TimeZoneDto(timeZone);
    }

    private User fresh(User user) {
        return userRepository.findById(user.getId())
                .orElseThrow(() -> new UsernameNotFoundException("User not found."));
    }
}

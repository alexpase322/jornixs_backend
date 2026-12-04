package com.apv.chronotrack.service;

import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.repository.CompanyRepository;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import java.time.Clock;

/** What the platform panel decided about a company: suspended, or free for a while. */
@Service
@RequiredArgsConstructor
public class CompanyAccess {

    private static final String SUSPENDED = CompanyAccess.class.getName() + ".SUSPENDED";

    private final CompanyRepository companyRepository;
    private final Clock clock;

    /** An administrator of a suspended company. Its workers keep working. */
    public boolean isRefused(UserDetails userDetails) {
        // The company is not loaded here, only its id is
        return userDetails instanceof User user && user.getRole().getRoleName() == RoleName.ROLE_ADMINISTRADOR
                && user.getCompany() != null
                && companyRepository.existsByIdAndSuspendedAtIsNotNull(user.getCompany().getId());
    }

    /** Until the end of the day, on the company's own calendar. */
    public boolean hasFreeAccess(Company company) {
        return company.getFreeAccessUntil() != null
                && !company.getFreeAccessUntil().isBefore(CompanyTime.today(company, clock));
    }

    public static ApiException suspended() {
        return new ApiException(HttpStatus.FORBIDDEN, "COMPANY_SUSPENDED",
                "This account is suspended. Please contact Jornixs support.");
    }

    /** The request goes on without a user; if that is not enough for it, the refusal says why. */
    public static void markSuspended(HttpServletRequest request) {
        request.setAttribute(SUSPENDED, true);
    }

    public static boolean wasSuspended(HttpServletRequest request) {
        return request.getAttribute(SUSPENDED) != null;
    }
}

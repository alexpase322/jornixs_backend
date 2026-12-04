package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.WorkplaceSignDto;
import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.exception.ResourceNotFoundException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.ScanSign;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkLocation;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.ScanSignRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.repository.WorkLocationRepository;
import com.apv.chronotrack.utils.ScanTokens;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.regex.Pattern;

/** The scan sign of each workplace: one link, the same for the QR code and the NFC card. */
@Service
@RequiredArgsConstructor
public class ScanSignService {

    private static final int TOKEN_BITS = 128;
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{22}");

    private final ScanSignRepository signRepository;
    private final WorkLocationRepository locationRepository;
    private final CompanyRepository companyRepository;
    private final UserRepository userRepository;
    private final ShiftLookup shiftLookup;
    private final AuditService auditService;

    @Value("${frontend.base.url}")
    private String frontendBaseUrl;

    /** Where a scanned sign is. */
    public record Place(WorkLocation workplace, Company company) {
    }

    /** What the printed sign shows. */
    public record Poster(String companyName, String workplaceName, String url) {
    }

    @Transactional(readOnly = true)
    public Place require(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            throw signNotFound();
        }
        ScanSign sign = signRepository.findByTokenAndRevokedAtIsNull(token).orElseThrow(ScanSignService::signNotFound);
        WorkLocation workplace = locationRepository.findById(sign.getWorkLocationId())
                .filter(location -> location.getCompany().getId().equals(sign.getCompanyId()))
                .orElseThrow(ScanSignService::signNotFound);
        return new Place(workplace, workplace.getCompany());
    }

    // --- Administrator ---

    @Transactional(readOnly = true)
    public WorkplaceSignDto get(User admin, Long workLocationId) {
        WorkLocation workplace = workplaceOf(fresh(admin), workLocationId);
        return toDto(workplace.getCompany(), current(workLocationId).orElse(null));
    }

    @Transactional
    public WorkplaceSignDto create(User admin, Long workLocationId) {
        return save(admin, workLocationId, false);
    }

    /** The old link stops working at once. */
    @Transactional
    public WorkplaceSignDto replace(User admin, Long workLocationId) {
        return save(admin, workLocationId, true);
    }

    @Transactional(readOnly = true)
    public Poster poster(User admin, Long workLocationId) {
        WorkLocation workplace = workplaceOf(fresh(admin), workLocationId);
        ScanSign sign = current(workLocationId)
                .orElseThrow(() -> new ResourceNotFoundException("This workplace has no scan sign yet."));
        return new Poster(workplace.getCompany().getCompanyName(), workplace.getName(), url(sign));
    }

    /** For a workplace that is being deleted. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeAll(Long workLocationId) {
        for (ScanSign sign : signRepository.findByWorkLocationIdAndRevokedAtIsNullOrderByIdAsc(workLocationId)) {
            sign.setRevokedAt(shiftLookup.now());
            signRepository.save(sign);
        }
    }

    private WorkplaceSignDto save(User admin, Long workLocationId, boolean replace) {
        User freshAdmin = fresh(admin);
        WorkLocation workplace = workplaceOf(freshAdmin, workLocationId);
        // Locked so two requests at once cannot leave two valid links
        Company company = companyRepository.findByIdForUpdate(workplace.getCompany().getId()).orElseThrow();
        Optional<ScanSign> existing = current(workLocationId);
        if (existing.isPresent() && !replace) {
            return toDto(company, existing.get());
        }
        if (CompanyTime.zoneOf(company) == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "TIME_ZONE_REQUIRED", "Set the company's time zone before creating a scan sign.");
        }
        revokeAll(workLocationId);
        ScanSign sign = new ScanSign();
        sign.setToken(ScanTokens.newToken(TOKEN_BITS));
        sign.setCompanyId(company.getId());
        sign.setWorkLocationId(workLocationId);
        sign.setCreatedAt(shiftLookup.now());
        ScanSign saved = signRepository.save(sign);
        auditService.logAction(freshAdmin, company, existing.isPresent() ? "SCAN_SIGN_REPLACED" : "SCAN_SIGN_CREATED",
                ScanSign.class.getSimpleName(), saved.getId(), "Scan sign of " + workplace.getName());
        return toDto(company, saved);
    }

    private Optional<ScanSign> current(Long workLocationId) {
        return signRepository.findByWorkLocationIdAndRevokedAtIsNullOrderByIdAsc(workLocationId).stream().findFirst();
    }

    private WorkplaceSignDto toDto(Company company, ScanSign sign) {
        return new WorkplaceSignDto(sign != null ? url(sign) : null, sign != null ? sign.getCreatedAt() : null, company.getTimeZone());
    }

    private String url(ScanSign sign) {
        return frontendBaseUrl.replaceAll("/+$", "") + "/s/" + sign.getToken();
    }

    private WorkLocation workplaceOf(User admin, Long workLocationId) {
        return locationRepository.findById(workLocationId)
                .filter(location -> location.getCompany().getId().equals(admin.getCompany().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Workplace not found."));
    }

    private User fresh(User user) {
        return userRepository.findById(user.getId())
                .orElseThrow(() -> new UsernameNotFoundException("User not found."));
    }

    private static ApiException signNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "SIGN_NOT_FOUND", "This sign is no longer valid.");
    }
}

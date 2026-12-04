package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.LinkedPhoneDto;
import com.apv.chronotrack.exception.ResourceNotFoundException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.ScanDevice;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.repository.ScanDeviceRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.utils.ScanTokens;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Phones that remember their worker for scanning. The credential is good for nothing else. */
@Service
@RequiredArgsConstructor
public class ScanDeviceService {

    public static final Duration LIFETIME = Duration.ofDays(90);

    private static final int TOKEN_BITS = 256;
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final ScanDeviceRepository deviceRepository;
    private final UserRepository userRepository;
    private final ShiftLookup shiftLookup;
    private final AuditService auditService;

    /** Only an active worker can use a phone to scan. */
    public static boolean isActiveWorker(User user) {
        return user.isAccountActive() && user.getRole().getRoleName() == RoleName.ROLE_TRABAJADOR;
    }

    /** The phone this credential belongs to, even when it can no longer be used. */
    @Transactional(readOnly = true)
    public Optional<ScanDevice> find(String credential) {
        if (credential == null || !TOKEN.matcher(credential).matches()) {
            return Optional.empty();
        }
        return deviceRepository.findByTokenHash(ScanTokens.sha256(credential));
    }

    /** The phone, when it can record time for its worker in this company right now. */
    @Transactional(readOnly = true)
    public Optional<ScanDevice> findLinked(String credential, Company company) {
        return find(credential)
                .filter(device -> device.getRevokedAt() == null && device.getExpiresAt().isAfter(shiftLookup.now()))
                .filter(device -> isActiveWorker(device.getUser()))
                .filter(device -> device.getUser().getCompany().getId().equals(company.getId()));
    }

    /** Remembers a phone. Returns the credential, which is not kept anywhere. */
    @Transactional
    public String create(User worker, String label) {
        String credential = ScanTokens.newToken(TOKEN_BITS);
        LocalDateTime now = shiftLookup.now();
        ScanDevice device = new ScanDevice();
        device.setUser(worker);
        device.setTokenHash(ScanTokens.sha256(credential));
        device.setLabel(label);
        device.setCreatedAt(now);
        device.setLastUsedAt(now);
        device.setExpiresAt(now.plus(LIFETIME));
        deviceRepository.save(device);
        return credential;
    }

    @Transactional
    public void renew(ScanDevice device) {
        LocalDateTime now = shiftLookup.now();
        deviceRepository.renew(device.getId(), now, now.plus(LIFETIME));
    }

    @Transactional
    public void revoke(ScanDevice device) {
        deviceRepository.revoke(device.getId(), shiftLookup.now());
    }

    @Transactional
    public void signOut(String credential) {
        find(credential).ifPresent(this::revoke);
    }

    /** Signs out every phone. A session from before cannot link one again without the password. */
    @Transactional
    public void revokeAll(User worker) {
        worker.setScanLinksValidFrom(LocalDateTime.now(ZoneOffset.UTC)); // compared with the session's issue time
        // Flushed first, so rows are locked in the same order as a scan: the worker, then the phone
        userRepository.saveAndFlush(worker);
        deviceRepository.revokeAll(worker, shiftLookup.now());
    }

    // --- Administrator ---

    @Transactional(readOnly = true)
    public List<LinkedPhoneDto> list(User admin, Long workerId) {
        return deviceRepository.findActive(workerOf(fresh(admin), workerId), shiftLookup.now()).stream()
                .map(device -> new LinkedPhoneDto(device.getId(), device.getLabel(), device.getCreatedAt(), device.getLastUsedAt()))
                .toList();
    }

    @Transactional
    public void signOutAll(User admin, Long workerId) {
        User freshAdmin = fresh(admin);
        User worker = workerOf(freshAdmin, workerId);
        revokeAll(worker);
        auditService.logAction(freshAdmin, freshAdmin.getCompany(), "SCAN_PHONES_SIGNED_OUT", User.class.getSimpleName(),
                worker.getId(), "All linked phones of " + worker.getEmail() + " were signed out");
    }

    private User workerOf(User admin, Long workerId) {
        return userRepository.findById(workerId)
                .filter(worker -> worker.getCompany().getId().equals(admin.getCompany().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Worker not found."));
    }

    private User fresh(User user) {
        return userRepository.findById(user.getId())
                .orElseThrow(() -> new UsernameNotFoundException("User not found."));
    }
}

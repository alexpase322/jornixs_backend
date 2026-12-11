package com.apv.chronotrack.service;

import com.apv.chronotrack.models.RegistrationInvitation;
import com.apv.chronotrack.repository.RegistrationInvitationRepository;
import com.apv.chronotrack.utils.AfterCommit;
import com.apv.chronotrack.utils.Emails;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class InvitationService {

    private final RegistrationInvitationRepository invitationRepository;
    private final EmailService emailService; // Reutilizamos el servicio de correo

    // Este método será llamado por el webhook de la pasarela de pagos
    // An e-mail has one invitation: if it was invited before, this replaces what it had
    @Transactional
    public void createAndSendInvitation(String email, String planId, String customerId, String subscriptionId) {
        RegistrationInvitation invitation = invitationRepository.findByEmailForUpdate(email).stream().findFirst()
                .orElseGet(() -> newInvitation(email));
        invitation.setPlanId(planId); // <-- Guardamos el plan
        invitation.setStripeCustomerId(customerId); // <-- Guardar
        invitation.setStripeSubscriptionId(subscriptionId); // <-- Guardar
        renewAndSend(invitation);
    }

    /** Without paying, for a while. The e-mail must have no invitation. */
    @Transactional
    public void createAndSendFreeInvitation(String email, String planId, LocalDate freeAccessUntil) {
        RegistrationInvitation invitation = newInvitation(email);
        invitation.setPlanId(planId);
        invitation.setFreeAccessUntil(freeAccessUntil);
        renewAndSend(invitation);
    }

    /** A new link for seven days; the one sent before stops working. */
    @Transactional
    public void renewAndSend(RegistrationInvitation invitation) {
        String email = invitation.getEmail();
        String token = UUID.randomUUID().toString();
        invitation.setToken(token);
        invitation.setExpiryDate(LocalDateTime.now().plusDays(7));
        invitationRepository.saveAndFlush(invitation);
        AfterCommit.run(() -> emailService.sendCompanyRegistrationInvite(email, token));
    }

    private static RegistrationInvitation newInvitation(String email) {
        RegistrationInvitation invitation = new RegistrationInvitation();
        invitation.setEmail(Emails.normalize(email));
        return invitation;
    }
}

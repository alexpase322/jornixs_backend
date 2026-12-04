package com.apv.chronotrack.platform;

import com.apv.chronotrack.service.PlanCatalog;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

@RestController
@RequestMapping("/api/platform")
@RequiredArgsConstructor
public class PlatformCompanyController {

    private final PlatformCompanyService companyService;

    public record FreeAccess(LocalDate until, String reason) {
    }

    public record NoteText(String text) {
    }

    @GetMapping("/companies")
    public List<PlatformCompanies.Row> list() {
        return companyService.list();
    }

    @GetMapping("/companies/{id}")
    public PlatformCompanyService.Detail detail(@PathVariable Long id) {
        return companyService.detail(id);
    }

    @PutMapping("/companies/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void edit(@PathVariable Long id, @RequestBody PlatformCompanyService.Edit body, @AuthenticationPrincipal PlatformPrincipal owner) {
        companyService.edit(owner, id, body);
    }

    @PostMapping("/companies/{id}/suspend")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void suspend(@PathVariable Long id, @RequestBody PlatformReason.Body body, @AuthenticationPrincipal PlatformPrincipal owner) {
        companyService.suspend(owner, id, body.reason());
    }

    @PostMapping("/companies/{id}/reactivate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reactivate(@PathVariable Long id, @RequestBody PlatformReason.Body body, @AuthenticationPrincipal PlatformPrincipal owner) {
        companyService.reactivate(owner, id, body.reason());
    }

    @PutMapping("/companies/{id}/free-access")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setFreeAccess(@PathVariable Long id, @RequestBody FreeAccess body, @AuthenticationPrincipal PlatformPrincipal owner) {
        companyService.setFreeAccess(owner, id, body.until(), body.reason());
    }

    @PostMapping("/companies/{id}/notes")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void addNote(@PathVariable Long id, @RequestBody NoteText body, @AuthenticationPrincipal PlatformPrincipal owner) {
        companyService.addNote(owner, id, body.text());
    }

    @DeleteMapping("/notes/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteNote(@PathVariable Long id, @AuthenticationPrincipal PlatformPrincipal owner) {
        companyService.deleteNote(owner, id);
    }

    @GetMapping("/plans")
    public Collection<PlanCatalog.Plan> plans() {
        return PlanCatalog.all();
    }
}

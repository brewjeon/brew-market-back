package com.brewmarket.report;

import com.brewmarket.auth.BrewOidcUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class ReportController {
    private final ReportService reports;

    ReportController(ReportService reports) {
        this.reports = reports;
    }

    @PostMapping("/reports/{targetType}/{targetId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void report(@AuthenticationPrincipal BrewOidcUser user,
                       @PathVariable("targetType") ReportService.TargetType targetType,
                       @PathVariable("targetId") long targetId,
                       @Valid @RequestBody ReportRequest request) {
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);

        reports.report(user.getUserId(), targetType, targetId, request.reason());
    }

    public record ReportRequest(@NotNull ReportService.Reason reason) {}
}

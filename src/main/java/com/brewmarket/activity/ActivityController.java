package com.brewmarket.activity;

import com.brewmarket.auth.BrewOidcUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/activities")
@RequiredArgsConstructor
class ActivityController {
    private final ActivityService activities;

    @GetMapping
    List<ActivityService.Activity> list(@AuthenticationPrincipal BrewOidcUser user, @RequestParam long neighborhoodId) {
        return activities.list(memberId(user), neighborhoodId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void create(@AuthenticationPrincipal BrewOidcUser user, @Valid @RequestBody CreateActivity request) {
        activities.create(memberId(user), request.neighborhoodId(), request.title(), request.meetingPlace(), request.startsAt());
    }

    @PutMapping("/{id}/cancellation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@AuthenticationPrincipal BrewOidcUser user, @PathVariable long id) {
        activities.cancel(memberId(user), id);
    }

    @PutMapping("/{id}/application")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void apply(@AuthenticationPrincipal BrewOidcUser user, @PathVariable long id) {
        activities.apply(memberId(user), id);
    }

    @DeleteMapping("/{id}/application")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void withdraw(@AuthenticationPrincipal BrewOidcUser user, @PathVariable long id) {
        activities.withdraw(memberId(user), id);
    }

    @GetMapping("/{id}/applicants")
    List<ActivityService.Applicant> applicants(@AuthenticationPrincipal BrewOidcUser user, @PathVariable long id) {
        return activities.applicants(memberId(user), id);
    }

    @PutMapping("/{id}/applicants/{applicantId}/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void accept(@AuthenticationPrincipal BrewOidcUser user, @PathVariable long id, @PathVariable long applicantId) {
        activities.accept(memberId(user), id, applicantId);
    }

    private long memberId(BrewOidcUser user) {
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return user.getUserId();
    }

    record CreateActivity(@Positive long neighborhoodId, @NotBlank @Size(max = 100) String title,
                          @NotBlank @Size(max = 200) String meetingPlace, @NotNull Instant startsAt) {}
}

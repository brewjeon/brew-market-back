package com.brewmarket.report;

import com.brewmarket.auth.BrewOidcUser;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class ReportOperatorAccess {
    private final Set<String> operatorIds;

    ReportOperatorAccess(@Value("${BREW_MARKET_REPORT_OPERATOR_IDS:}") String configuredIds) {
        operatorIds = Arrays.stream(configuredIds.split(","))
                .map(String::strip)
                .filter(id -> !id.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    public boolean canReview(long userId) {
        return operatorIds.contains(Long.toString(userId));
    }

    long requireOperator(BrewOidcUser user) {
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        if (!canReview(user.getUserId())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);

        return user.getUserId();
    }
}

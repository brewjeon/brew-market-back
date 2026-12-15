package com.brewmarket.auth;

import com.brewmarket.report.ReportOperatorAccess;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/auth")
public class AuthController {
    private final ReportOperatorAccess reportOperators;

    AuthController(ReportOperatorAccess reportOperators) {
        this.reportOperators = reportOperators;
    }

    @GetMapping("/me")
    public MemberResponse me(
            @AuthenticationPrincipal BrewOidcUser user
    ) {
        // 예상한 인증 사용자 정보가 없으면 거부
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }

        return new MemberResponse(user.getUserId(), reportOperators.canReview(user.getUserId()));
    }

    public record MemberResponse(Long userId, boolean reportOperator) {}

    // 로그인한 화면에서 로그아웃 요청에 사용할 CSRF 토큰 조회
    @GetMapping("/csrf")
    public CsrfResponse csrf(CsrfToken csrfToken) {
        // 요청에 넣을 헤더 이름과 토큰 값만 해당
        return new CsrfResponse(
                csrfToken.getHeaderName(),
                csrfToken.getToken()
        );
    }

    // 화면에서 필요한 값만 전달하기 위한 응답 구조
    public record CsrfResponse(String headerName, String token) {
    }
}

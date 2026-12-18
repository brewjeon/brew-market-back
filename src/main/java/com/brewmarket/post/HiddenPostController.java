package com.brewmarket.post;

import com.brewmarket.auth.BrewOidcUser;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/hidden-posts")
public class HiddenPostController {
    private final HiddenPostService service;

    HiddenPostController(HiddenPostService service) {
        this.service = service;
    }

    @GetMapping
    public HiddenPostService.HiddenPage list(@AuthenticationPrincipal BrewOidcUser user,
            @RequestParam(name = "beforeId", required = false) Long beforeId) {
        return service.list(userId(user), beforeId);
    }

    @GetMapping("/{postId}")
    public HiddenPostService.HiddenState state(@AuthenticationPrincipal BrewOidcUser user,
            @PathVariable("postId") long postId) {
        return service.state(userId(user), postId);
    }

    @PostMapping("/{postId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void hide(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("postId") long postId) {
        service.hide(userId(user), postId);
    }

    @DeleteMapping("/{postId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void show(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("postId") long postId) {
        service.show(userId(user), postId);
    }

    private long userId(BrewOidcUser user) {
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return user.getUserId();
    }
}

package com.brewmarket.post;

import org.springframework.web.bind.annotation.RequestParam;
import java.time.Instant;

import com.brewmarket.auth.BrewOidcUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

// 게시글 관련 웹 요청을 받고 데이터를 응답
@RestController
@RequestMapping("/posts")
@RequiredArgsConstructor
public class PostController {

    @GetMapping(value = "/{postId}/trade-events", produces = "text/event-stream")
    public SseEmitter tradeEvents(@PathVariable("postId") Long postId) {
        return postService.subscribeTradeStatus(postId);
    }

    // 게시글 조회와 등록에 사용할 서비스 객체의 참조 보관
    private final PostService postService;

    @PatchMapping("/{postId}/status")
    public ResponseEntity<Void> changeStatus(
            @PathVariable("postId") Long postId,
            @AuthenticationPrincipal BrewOidcUser user,
            @Valid @RequestBody ChangePostStatusRequest request
    ) {
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        postService.changeStatus(postId, user.getUserId(), request.status());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{postId}")
    public ResponseEntity<Void> delete(
            @PathVariable("postId") Long postId,
            @AuthenticationPrincipal BrewOidcUser user
    ) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        postService.delete(postId, user.getUserId());
        return ResponseEntity.noContent().build();
    }

    @PatchMapping(value = "/{postId}", consumes = "application/json")
    public ResponseEntity<Void> update(
            @PathVariable("postId") Long postId,
            @AuthenticationPrincipal BrewOidcUser user,
            @Valid @RequestBody UpdatePostRequest request
    ) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }

        postService.update(postId, user.getUserId(),
                request.title(), request.description(), request.price(), request.neighborhoodId());
        return ResponseEntity.noContent().build();
    }

    @GetMapping(params = "paged=true")
    public PostPageResponse findPage(
            @AuthenticationPrincipal BrewOidcUser user,
            @RequestParam(value = "beforeTime", required = false) Instant beforeTime,
            @RequestParam(value = "beforeId", required = false) Long beforeId,
            @RequestParam(value = "keyword", defaultValue = "") String keyword,
            @RequestParam(value = "neighborhoodId", required = false) Long neighborhoodId,
            @RequestParam(value = "forSaleOnly", defaultValue = "false") boolean forSaleOnly,
            @RequestParam(value = "minPrice", required = false) Long minPrice,
            @RequestParam(value = "maxPrice", required = false) Long maxPrice,
            @RequestParam(value = "sort", defaultValue = "NEWEST") PostSort sort,
            @RequestParam(value = "beforePrice", required = false) Long beforePrice
    ) {
        return postService.findPage(beforeTime, beforeId, keyword, neighborhoodId, forSaleOnly,
                minPrice, maxPrice, sort, beforePrice, user == null ? null : user.getUserId());
    }

    @GetMapping("/mine")
    public PostPageResponse findMine(
            @AuthenticationPrincipal BrewOidcUser user,
            @RequestParam(value = "beforeTime", required = false) Instant beforeTime,
            @RequestParam(value = "beforeId", required = false) Long beforeId
    ) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        return postService.findMine(user.getUserId(), beforeTime, beforeId);
    }

    // GET /posts 요청에는 최신 게시글 목록을 반환
    @GetMapping
    public List<PostSummaryResponse> findLatest(@AuthenticationPrincipal BrewOidcUser user) {
        if (user == null) return postService.findLatest();

        return postService.findPage(null, null, "", null, false, null, null, PostSort.NEWEST, null,
                user.getUserId()).items();
    }

    // 주소에 들어온 게시글 번호로 상세 정보 한 건 조회
    @GetMapping("/{postId}")
    public PostDetailResponse findDetail(
            @PathVariable("postId") Long postId,
            @AuthenticationPrincipal BrewOidcUser user
    ) {
        // 회원 번호는 요청 값이 아닌 서버 인증 정보에서 가져온다.
        return postService.findDetail(postId, user == null ? null : user.getUserId());
    }

    // POST /posts 요청을 게시글 등록 처리와 연결
    @PostMapping(consumes = "application/json")
    public ResponseEntity<CreatePostResponse> create(
            // 서버가 관리하는 현재 로그인 사용자 정보
            @AuthenticationPrincipal BrewOidcUser user,

            // 화면에서 받은 게시글 내용과 입력값 검증
            @Valid @RequestBody CreatePostRequest request
    ) {
        // 예상한 로그인 사용자 정보가 없으면 등록 중단
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }

        // 작성자는 로그인 정보에서, 게시글 내용은 요청 본문에서 가져옴
        Long postId = postService.create(
                user.getUserId(),
                request.title(),
                request.description(),
                request.price(),
                request.neighborhoodId()
        );

        // 생성된 게시글 번호를 응답 본문에 담아 반환
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new CreatePostResponse(postId));
    }
}

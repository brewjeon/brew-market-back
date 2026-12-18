package com.brewmarket.post;

import java.time.Instant;
import com.brewmarket.inquiry.InquiryUpdates;
import com.brewmarket.neighborhood.NeighborhoodService;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import com.brewmarket.user.UserRepository;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

@Service
@RequiredArgsConstructor
public class PostService {

    private final UserRepository userRepository;
    private final NeighborhoodService neighborhoods;
    private final PostRepository postRepository;
    private final PostImageRepository postImageRepository;
    private final ImageDeletionQueue imageDeletionQueue;
    private final InquiryUpdates inquiryUpdates;

    @Transactional(readOnly = true)
    public PostPageResponse findPage(Instant beforeTime, Long beforeId) {
        return findPage(beforeTime, beforeId, "");
    }

    @Transactional(readOnly = true)
    public PostPageResponse findPage(Instant beforeTime, Long beforeId, String keyword) {
        return findPage(beforeTime, beforeId, keyword, null);
    }

    @Transactional(readOnly = true)
    public PostPageResponse findPage(Instant beforeTime, Long beforeId, String keyword, Long neighborhoodId) {
        return findPage(beforeTime, beforeId, keyword, neighborhoodId, false);
    }

    @Transactional(readOnly = true)
    public PostPageResponse findPage(Instant beforeTime, Long beforeId, String keyword, Long neighborhoodId,
                                     boolean forSaleOnly) {
        return findPage(beforeTime, beforeId, keyword, neighborhoodId, forSaleOnly, null, null, PostSort.NEWEST, null);
    }

    @Transactional(readOnly = true)
    public PostPageResponse findPage(Instant beforeTime, Long beforeId, String keyword, Long neighborhoodId,
                                     boolean forSaleOnly, Long minPrice, Long maxPrice, PostSort sort, Long beforePrice) {
        return findPage(beforeTime, beforeId, keyword, neighborhoodId, forSaleOnly, minPrice, maxPrice,
                sort, beforePrice, null);
    }

    @Transactional(readOnly = true)
    public PostPageResponse findPage(Instant beforeTime, Long beforeId, String keyword, Long neighborhoodId,
                                     boolean forSaleOnly, Long minPrice, Long maxPrice, PostSort sort, Long beforePrice,
                                     Long viewerId) {
        String query = keyword == null ? "" : keyword.strip();

        if (query.length() > 100 || (neighborhoodId != null && neighborhoodId <= 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }

        validateCursor(beforeTime, beforeId);

        boolean priceAscending = sort == PostSort.PRICE_ASC;
        boolean priceDescending = sort == PostSort.PRICE_DESC;
        boolean firstPage = beforeTime == null;

        if ((minPrice != null && minPrice < 0) || (maxPrice != null && maxPrice < 0)
                || (minPrice != null && maxPrice != null && minPrice > maxPrice)
                || ((beforePrice != null) != (!firstPage && (priceAscending || priceDescending)))
                || (beforePrice != null && beforePrice < 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }

        Sort newest = Sort.by(Sort.Direction.DESC, "createdAt", "id");
        Sort ordering = switch (sort) {
            case NEWEST -> newest;
            case PRICE_ASC -> Sort.by("price").and(newest);
            case PRICE_DESC -> Sort.by(Sort.Direction.DESC, "price").and(newest);
        };

        // 한 건을 더 읽어 다음 목록 존재 여부를 판단한다.
        PageRequest pageRequest = PageRequest.of(0, 21, ordering);
        List<Post> rows = postRepository.searchPage(viewerId, query, neighborhoodId, forSaleOnly, minPrice, maxPrice,
                priceAscending, priceDescending, firstPage, beforePrice, beforeTime, beforeId, pageRequest);

        return toPage(rows);
    }

    @Transactional(readOnly = true)
    public PostPageResponse findMine(Long sellerId, Instant beforeTime, Long beforeId) {
        validateCursor(beforeTime, beforeId);
        var limit = PageRequest.of(0, 21);
        var rows = beforeTime == null
                ? postRepository.findBySellerIdAndDeletedAtIsNullOrderByCreatedAtDescIdDesc(sellerId, limit)
                : postRepository.findNextMine(sellerId, beforeTime, beforeId, limit);
        return toPage(rows);
    }

    private void validateCursor(Instant beforeTime, Long beforeId) {
        if ((beforeTime == null) != (beforeId == null) || (beforeId != null && beforeId <= 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
    }

    private PostPageResponse toPage(List<Post> rows) {
        boolean hasNext = rows.size() > 20;

        List<Post> visible = rows.subList(0, Math.min(20, rows.size()));
        Post last = hasNext ? visible.get(visible.size() - 1) : null;

        return new PostPageResponse(
                visible.stream().map(PostSummaryResponse::from).toList(),
                hasNext,
                last == null ? null : last.getCreatedAt(),
                last == null ? null : last.getId(),
                last == null ? null : last.getPrice().toString()
        );
    }

    @Transactional
    public void changeStatus(Long postId, Long userId, PostStatus status) {
        Post post = findActivePostForUpdate(postId);

        if (!post.getSellerId().equals(userId)) {
            throw new PostAccessDeniedException();
        }

        if (post.getStatus() != PostStatus.COMPLETED && post.getStatus() != status
                && (post.hasSelectedReservation() || status == PostStatus.RESERVED)) {
            throw new PostReservationConflictException("대화방에서 예약을 확인하거나 변경해 주세요.");
        }

        PostStatus previous = post.getStatus();
        post.changeStatus(status);
        if (previous != post.getStatus()) {
            inquiryUpdates.publishReservationChange(postId);
        }
    }

    @Transactional
    public void delete(Long postId, Long userId) {
        Post post = findActivePostForUpdate(postId);

        if (!post.getSellerId().equals(userId)) {
            throw new PostAccessDeniedException();
        }

        if (post.hasSelectedReservation() && post.getStatus() == PostStatus.RESERVED) {
            throw new PostReservationConflictException("예약을 취소하거나 거래를 완료한 뒤 게시글을 삭제해 주세요.");
        }

        var keys = postImageRepository.findByPostIdOrderByPositionAsc(postId).stream()
                .map(PostImage::getImageKey).toList();
        postImageRepository.deleteByPostId(postId);
        postImageRepository.flush();
        postRepository.delete(post);
        postRepository.flush();
        imageDeletionQueue.schedule(keys);
    }

    private Post findActivePost(Long postId) {
        return postRepository.findByIdAndDeletedAtIsNull(postId)
                .orElseThrow(PostNotFoundException::new);
    }

    public SseEmitter subscribeTradeStatus(Long postId) {
        findActivePost(postId);
        return inquiryUpdates.subscribePost(postId);
    }

    private Post findActivePostForUpdate(Long postId) {
        return postRepository.findByIdForUpdate(postId)
                .filter(post -> post.getDeletedAt() == null)
                .orElseThrow(PostNotFoundException::new);
    }

    @Transactional
    public void update(Long postId, Long userId, String title, String description, Long price, Long neighborhoodId) {
        Post post = findActivePostForUpdate(postId);

        if (!post.getSellerId().equals(userId)) {
            throw new PostAccessDeniedException();
        }

        post.requireEditable();
        // 조회한 엔티티의 변경은 트랜잭션이 커밋될 때 DB에 반영됩니다.
        Long selected = neighborhoodId == null ? post.getNeighborhoodId() : neighborhoodId;
        neighborhoods.requireActive(userId, selected);
        post.updateContent(title, description, price);
        post.selectNeighborhood(selected);
    }

    @Transactional(readOnly = true)
    public PostDetailResponse findDetail(Long postId, Long viewerId) {
        // 저장소의 기본 단건 조회 사용. 해당 게시글이 없으면 예외로 중단
        Post post = findActivePost(postId);

        return PostDetailResponse.from(post, viewerId, postImageRepository.findByPostIdOrderByPositionAsc(postId),
                neighborhoods.findName(post.getNeighborhoodId()));
    }

    // 조회한 엔티티를 그대로 노출하지 않고 공개할 목록 정보로 변환
    @Transactional(readOnly = true)
    public List<PostSummaryResponse> findLatest() {
        return postRepository.findTop20ByDeletedAtIsNullOrderByCreatedAtDescIdDesc()
                .stream()
                .map(PostSummaryResponse::from)
                .toList();
    }

    @Transactional
    public Long create(
            Long sellerId,
            String title,
            String description,
            Long price
    ) {
        return savePost(sellerId, title, description, price, null);
    }

    @Transactional
    public Long create(Long sellerId, String title, String description, Long price, Long neighborhoodId) {
        neighborhoods.requireActive(sellerId, neighborhoodId);
        return savePost(sellerId, title, description, price, neighborhoodId);
    }

    private Long savePost(Long sellerId, String title, String description, Long price, Long neighborhoodId) {
        Post post = new Post(sellerId, title, description, price);
        post.selectNeighborhood(neighborhoodId);

        if (!userRepository.existsById(sellerId)) {
            throw new IllegalArgumentException("존재하지 않는 판매자입니다.");
        }

        Post savedPost = postRepository.saveAndFlush(post);

        return savedPost.getId();
    }
}

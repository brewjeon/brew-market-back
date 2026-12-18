package com.brewmarket.post;

import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class HiddenPostService {
    public record HiddenPage(List<PostSummaryResponse> items, boolean hasNext, Long nextId) {}
    public record HiddenState(boolean hidden) {}

    private final HiddenPostRepository hiddenPosts;
    private final PostRepository posts;

    HiddenPostService(HiddenPostRepository hiddenPosts, PostRepository posts) {
        this.hiddenPosts = hiddenPosts;
        this.posts = posts;
    }

    @Transactional
    public void hide(long userId, long postId) {
        if (postId <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);

        if (hiddenPosts.addIfAbsent(userId, postId) == 0) {
            Post post = posts.findByIdAndDeletedAtIsNull(postId).orElseThrow(PostNotFoundException::new);
            if (post.getSellerId().equals(userId)) throw new PostAccessDeniedException();
        }
    }

    @Transactional
    public void show(long userId, long postId) {
        hiddenPosts.remove(userId, postId);
    }

    @Transactional(readOnly = true)
    public HiddenState state(long userId, long postId) {
        return new HiddenState(hiddenPosts.existsByUserIdAndPost_Id(userId, postId));
    }

    @Transactional(readOnly = true)
    public HiddenPage list(long userId, Long beforeId) {
        if (beforeId != null && beforeId <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);

        var rows = hiddenPosts.findPage(userId, beforeId == null ? Long.MAX_VALUE : beforeId, PageRequest.of(0, 21));
        boolean hasNext = rows.size() > 20;
        var visible = rows.subList(0, Math.min(rows.size(), 20));
        return new HiddenPage(visible.stream().map(row -> PostSummaryResponse.from(row.getPost())).toList(),
                hasNext, hasNext ? visible.getLast().getId() : null);
    }
}

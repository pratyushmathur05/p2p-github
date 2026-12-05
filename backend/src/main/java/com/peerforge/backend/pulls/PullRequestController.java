package com.peerforge.backend.pulls;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/repositories/{rid}/pulls")
public class PullRequestController {

    private final PullRequestService pullRequestService;

    public PullRequestController(PullRequestService pullRequestService) {
        this.pullRequestService = pullRequestService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PullRequestDtos.PullRequestResponse createPullRequest(
            @PathVariable String rid,
            @Valid @RequestBody PullRequestDtos.CreatePullRequestRequest request,
            Authentication authentication
    ) {
        return pullRequestService.createPullRequest(rid, request, authentication);
    }

    @GetMapping
    public List<PullRequestDtos.PullRequestResponse> listPullRequests(
            @PathVariable String rid,
            @RequestParam(required = false) String status
    ) {
        return pullRequestService.listPullRequests(rid, status);
    }

    @GetMapping("/{prNumber}")
    public PullRequestDtos.PullRequestResponse getPullRequest(
            @PathVariable String rid,
            @PathVariable int prNumber
    ) {
        return pullRequestService.getPullRequest(rid, prNumber);
    }

    @GetMapping("/{prNumber}/diff")
    public PullRequestDtos.PullRequestDiffResponse getPullRequestDiff(
            @PathVariable String rid,
            @PathVariable int prNumber
    ) {
        return pullRequestService.getPullRequestDiff(rid, prNumber);
    }

    @PostMapping("/{prNumber}/merge")
    public PullRequestDtos.PullRequestResponse mergePullRequest(
            @PathVariable String rid,
            @PathVariable int prNumber,
            @RequestBody(required = false) PullRequestDtos.MergePullRequestRequest request,
            Authentication authentication
    ) {
        PullRequestDtos.MergeStrategyType strategy =
                request != null && request.strategy() != null
                        ? request.strategy()
                        : PullRequestDtos.MergeStrategyType.MERGE_COMMIT;
        return pullRequestService.mergePullRequest(rid, prNumber, strategy, authentication);
    }

    @PostMapping("/{prNumber}/close")
    public PullRequestDtos.PullRequestResponse closePullRequest(
            @PathVariable String rid,
            @PathVariable int prNumber,
            Authentication authentication
    ) {
        return pullRequestService.closePullRequest(rid, prNumber, authentication);
    }

    @GetMapping("/{prNumber}/comments")
    public List<PullRequestDtos.PullRequestCommentResponse> listComments(
            @PathVariable String rid,
            @PathVariable int prNumber
    ) {
        return pullRequestService.listComments(rid, prNumber);
    }

    @PostMapping("/{prNumber}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    public PullRequestDtos.PullRequestCommentResponse addComment(
            @PathVariable String rid,
            @PathVariable int prNumber,
            @Valid @RequestBody PullRequestDtos.CreateCommentRequest request,
            Authentication authentication
    ) {
        return pullRequestService.addComment(rid, prNumber, request, authentication);
    }
}

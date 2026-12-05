package com.peerforge.backend.git.http;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

@RestController
public class GitSmartHttpController {

    private final GitSmartHttpService gitSmartHttpService;

    public GitSmartHttpController(GitSmartHttpService gitSmartHttpService) {
        this.gitSmartHttpService = gitSmartHttpService;
    }

    @GetMapping("/git/{rid}.git/info/refs")
    public void infoRefs(
            @PathVariable String rid,
            @RequestParam("service") String service,
            @RequestParam(value = "peerId", required = false) String peerId,
            HttpServletRequest request,
            HttpServletResponse response
    ) throws IOException {
        gitSmartHttpService.advertiseRefs(rid, service, peerId, request, response);
    }

    @GetMapping("/git/peers/{peerId}/{rid}.git/info/refs")
    public void peerInfoRefs(
            @PathVariable String peerId,
            @PathVariable String rid,
            @RequestParam("service") String service,
            HttpServletRequest request,
            HttpServletResponse response
    ) throws IOException {
        gitSmartHttpService.advertiseRefs(rid, service, peerId, request, response);
    }

    @PostMapping("/git/{rid}.git/git-upload-pack")
    public void uploadPack(
            @PathVariable String rid,
            @RequestParam(value = "peerId", required = false) String peerId,
            HttpServletRequest request,
            HttpServletResponse response
    ) throws IOException {
        gitSmartHttpService.uploadPack(rid, peerId, request, response);
    }

    @PostMapping("/git/peers/{peerId}/{rid}.git/git-upload-pack")
    public void peerUploadPack(
            @PathVariable String peerId,
            @PathVariable String rid,
            HttpServletRequest request,
            HttpServletResponse response
    ) throws IOException {
        gitSmartHttpService.uploadPack(rid, peerId, request, response);
    }

    @PostMapping("/git/{rid}.git/git-receive-pack")
    public void receivePack(
            @PathVariable String rid,
            HttpServletRequest request,
            HttpServletResponse response
    ) throws IOException {
        gitSmartHttpService.receivePack(rid, request, response);
    }
}

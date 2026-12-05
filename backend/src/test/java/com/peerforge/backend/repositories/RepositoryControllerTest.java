package com.peerforge.backend.repositories;

import com.peerforge.backend.common.GlobalExceptionHandler;
import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.common.ResourceConflictException;
import com.peerforge.backend.common.ResourceNotFoundException;
import com.peerforge.backend.git.GitRefInfo;
import com.peerforge.backend.git.browse.GitBrowseService;
import com.peerforge.backend.security.JwtService;
import com.peerforge.backend.security.UserStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RepositoryController.class)
@Import(GlobalExceptionHandler.class)
@WithMockUser(username = "alice")
class RepositoryControllerTest {

    private static final String VALID_RID = "a".repeat(64);
    private static final String VALID_PEER_ID = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RepositoryService repositoryService;

    @MockitoBean
    private ReplicationService replicationService;

    @MockitoBean
    private GitBrowseService gitBrowseService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private UserStore userStore;

    @Test
    void createRepositoryReturns201() throws Exception {
        RepositoryResponse response = new RepositoryResponse(
                VALID_RID, "demo", "desc", VALID_PEER_ID, "{}", OffsetDateTime.now(ZoneOffset.UTC), OffsetDateTime.now(ZoneOffset.UTC));
        when(repositoryService.createRepository(any(), any())).thenReturn(response);

        mockMvc.perform(post("/api/v1/repositories")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"demo","description":"desc","creatorPeerId":"%s"}
                                """.formatted(VALID_PEER_ID)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.rid").value(VALID_RID))
                .andExpect(jsonPath("$.name").value("demo"));
    }

    @Test
    void createRepositoryRejectsInvalidPayloadWith400() throws Exception {
        mockMvc.perform(post("/api/v1/repositories")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"","creatorPeerId":""}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void getAndListRepositoriesAndErrorStatuses() throws Exception {
        RepositoryResponse response = new RepositoryResponse(
                VALID_RID, "demo", "desc", VALID_PEER_ID, "{}", OffsetDateTime.now(ZoneOffset.UTC), OffsetDateTime.now(ZoneOffset.UTC));
        when(repositoryService.listRepositories()).thenReturn(List.of(response));
        when(repositoryService.getRepository(VALID_RID)).thenReturn(response);
        when(repositoryService.getRepository("b".repeat(64))).thenThrow(new ResourceNotFoundException("Not found"));
        when(repositoryService.getRepository("bad-rid")).thenThrow(new InvalidRequestException("Invalid RID"));
        when(repositoryService.listRepositoryRefs(VALID_RID, VALID_PEER_ID))
                .thenReturn(List.of(new GitRefInfo(VALID_PEER_ID, "refs/heads/main", "c".repeat(40))));

        mockMvc.perform(get("/api/v1/repositories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].rid").value(VALID_RID));

        mockMvc.perform(get("/api/v1/repositories/" + VALID_RID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rid").value(VALID_RID));

        mockMvc.perform(get("/api/v1/repositories/" + "b".repeat(64)))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/repositories/bad-rid"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/repositories/" + VALID_RID + "/refs").param("peerId", VALID_PEER_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].refName").value("refs/heads/main"));
    }

    @Test
    void duplicateRepositoryReturns409() throws Exception {
        when(repositoryService.createRepository(any(), any())).thenThrow(new ResourceConflictException("Already exists"));

        mockMvc.perform(post("/api/v1/repositories")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"demo","creatorPeerId":"%s"}
                                """.formatted(VALID_PEER_ID)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void announceAndSyncEndpointsReturn200() throws Exception {
        when(replicationService.announceRepository(VALID_RID))
                .thenReturn(new ReplicationService.AnnounceResult(VALID_RID, VALID_PEER_ID, "b".repeat(64), 1));
        when(replicationService.syncRepository(VALID_RID, VALID_PEER_ID))
                .thenReturn(new ReplicationService.SyncResult(VALID_RID, List.of(VALID_PEER_ID), 1));

        mockMvc.perform(post("/api/v1/repositories/" + VALID_RID + "/announce").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rid").value(VALID_RID))
                .andExpect(jsonPath("$.refCount").value(1));

        mockMvc.perform(post("/api/v1/repositories/" + VALID_RID + "/sync").with(csrf()).param("peerId", VALID_PEER_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.syncedPeers[0]").value(VALID_PEER_ID))
                .andExpect(jsonPath("$.refsUpdated").value(1));
    }
}

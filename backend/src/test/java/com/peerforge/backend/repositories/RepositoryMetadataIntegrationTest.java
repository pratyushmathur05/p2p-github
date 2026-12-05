package com.peerforge.backend.repositories;

import com.peerforge.backend.git.GitStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@WithMockUser(username = "alice")
class RepositoryMetadataIntegrationTest {

    private static final String VALID_PEER_ID = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";

    @TempDir
    static Path tempReposDir;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:peerforge_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        registry.add("spring.datasource.driverClassName", () -> "org.h2.Driver");
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
        registry.add("peerforge.storage.repositories-dir", () -> tempReposDir.toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private GitStorageService gitStorageService;

    @Autowired
    private RepositoryMetadataStore metadataStore;

    @Test
    void createsPersistsAndListsRepositoryEndToEnd() throws Exception {
        String responseBody = mockMvc.perform(post("/api/v1/repositories")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "e2e-repo",
                                  "description": "End to end test",
                                  "creatorPeerId": "%s",
                                  "nonce": "0123456789abcdef0123456789abcdef"
                                }
                                """.formatted(VALID_PEER_ID)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("e2e-repo"))
                .andReturn()
                .getResponse()
                .getContentAsString();

        RepositoryEntity saved = metadataStore.findAll().get(0);
        assertThat(responseBody).contains(saved.getRid());
        assertThat(gitStorageService.repositoryExists(saved.getRid())).isTrue();

        mockMvc.perform(get("/api/v1/repositories/" + saved.getRid()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rid").value(saved.getRid()));

        mockMvc.perform(get("/api/v1/repositories/" + saved.getRid() + "/refs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
    }
}

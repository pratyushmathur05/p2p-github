package com.peerforge.backend.repositories;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RepositoryServiceTest {

    private static final String VALID_PEER_ID = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";

    @Mock
    private GitStorageService gitStorageService;

    @Mock
    private RepositoryMetadataStore metadataStore;

    private RepositoryService repositoryService;

    @BeforeEach
    void setUp() {
        repositoryService = new RepositoryService(
                new RepositoryIdService(new ObjectMapper()),
                gitStorageService,
                metadataStore
        );
    }

    @Test
    void createsRepositoryAndSavesMetadata() {
        when(metadataStore.existsById(anyString())).thenReturn(false);
        when(metadataStore.save(any(RepositoryEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        CreateRepositoryRequest req = new CreateRepositoryRequest(
                "demo-repo", "Test repo", VALID_PEER_ID, "0123456789abcdef0123456789abcdef");

        RepositoryResponse res = repositoryService.createRepository(req);

        assertThat(res.rid()).matches("^[0-9a-f]{64}$");
        assertThat(res.name()).isEqualTo("demo-repo");
        assertThat(res.creatorPeerId()).isEqualTo(VALID_PEER_ID);
        verify(gitStorageService).initBareRepository(res.rid());
        verify(metadataStore).save(any(RepositoryEntity.class));
    }

    @Test
    void deletesBareRepoIfDatabaseSaveFails() {
        when(metadataStore.existsById(anyString())).thenReturn(false);
        when(metadataStore.save(any(RepositoryEntity.class))).thenThrow(new RuntimeException("DB unavailable"));

        CreateRepositoryRequest req = new CreateRepositoryRequest(
                "rollback-repo", "Should roll back", VALID_PEER_ID, "0123456789abcdef0123456789abcdef");

        assertThatThrownBy(() -> repositoryService.createRepository(req))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("DB unavailable");

        verify(gitStorageService).initBareRepository(anyString());
        verify(gitStorageService).deleteRepository(anyString());
    }
}

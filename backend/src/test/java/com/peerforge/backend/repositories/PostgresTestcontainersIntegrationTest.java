package com.peerforge.backend.repositories;

import com.peerforge.backend.git.GitStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class PostgresTestcontainersIntegrationTest {

    private static final String VALID_PEER_ID = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("peerforge")
            .withUsername("peerforge")
            .withPassword("peerforge");

    @TempDir
    static Path tempReposDir;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("peerforge.storage.repositories-dir", () -> tempReposDir.toString());
    }

    @Autowired
    private RepositoryService repositoryService;

    @Autowired
    private GitStorageService gitStorageService;

    @Test
    void flywayMigrationAndPostgresPersistenceWorkEndToEnd() {
        RepositoryResponse created = repositoryService.createRepository(
                new CreateRepositoryRequest("pg-repo", "Postgres test", VALID_PEER_ID, "abcdef0123456789abcdef0123456789"));

        assertThat(gitStorageService.repositoryExists(created.rid())).isTrue();
        assertThat(repositoryService.getRepository(created.rid()).name()).isEqualTo("pg-repo");
    }
}

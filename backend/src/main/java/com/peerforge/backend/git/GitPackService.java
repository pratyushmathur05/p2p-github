package com.peerforge.backend.git;

import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.common.ResourceNotFoundException;
import org.eclipse.jgit.internal.storage.pack.PackWriter;
import org.eclipse.jgit.lib.NullProgressMonitor;
import org.eclipse.jgit.lib.ObjectDatabase;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.PackParser;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class GitPackService {

    private final GitStorageService gitStorageService;

    public GitPackService(GitStorageService gitStorageService) {
        this.gitStorageService = gitStorageService;
    }

    public byte[] exportPack(String rid, List<String> wantRefs, List<String> haveOids) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportPackToStream(rid, wantRefs, haveOids, baos);
        return baos.toByteArray();
    }

    public void exportPackToStream(String rid, List<String> wantRefs, List<String> haveOids, OutputStream out) {
        if (!gitStorageService.repositoryExists(rid)) {
            throw new ResourceNotFoundException("Repository not found: " + rid);
        }
        Path repoPath = gitStorageService.resolveSafeRepoPath(rid);

        try (Repository repo = openBareRepository(repoPath);
             PackWriter pw = new PackWriter(repo)) {
            Set<ObjectId> wants = resolveWantObjectIds(repo, wantRefs);
            if (wants.isEmpty()) {
                return;
            }
            Set<ObjectId> haves = parseHaveObjectIds(haveOids);

            pw.setDeltaBaseAsOffset(true);
            pw.preparePack(NullProgressMonitor.INSTANCE, wants, haves);
            pw.writePack(NullProgressMonitor.INSTANCE, NullProgressMonitor.INSTANCE, out);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to export Git packfile for RID: " + rid, e);
        }
    }

    public void importPack(String rid, byte[] packBytes) {
        if (packBytes == null || packBytes.length == 0) {
            throw new InvalidRequestException("Packfile bytes must not be empty");
        }
        try (ByteArrayInputStream in = new ByteArrayInputStream(packBytes)) {
            importPack(rid, in);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to close packfile buffer", e);
        }
    }

    public void importPack(String rid, InputStream packStream) {
        if (packStream == null) {
            throw new InvalidRequestException("Packfile stream must not be null");
        }
        if (!gitStorageService.repositoryExists(rid)) {
            throw new ResourceNotFoundException("Repository not found: " + rid);
        }
        Path repoPath = gitStorageService.resolveSafeRepoPath(rid);

        try (Repository repo = openBareRepository(repoPath);
             ObjectInserter inserter = repo.newObjectInserter()) {
            PackParser parser = inserter.newPackParser(packStream);
            parser.setAllowThin(true);
            parser.parse(NullProgressMonitor.INSTANCE);
            inserter.flush();
        } catch (IOException e) {
            throw new InvalidRequestException("Failed to parse/import Git packfile: " + e.getMessage(), e);
        }
    }

    public void verifyObjectsExist(String rid, Collection<String> objectIds) {
        if (objectIds == null || objectIds.isEmpty()) {
            return;
        }
        Path repoPath = gitStorageService.resolveSafeRepoPath(rid);
        try (Repository repo = openBareRepository(repoPath)) {
            ObjectDatabase odb = repo.getObjectDatabase();
            for (String oidHex : objectIds) {
                ObjectId oid = ObjectId.fromString(oidHex);
                if (!odb.has(oid)) {
                    throw new InvalidRequestException("Referenced Git object missing after pack import: " + oidHex);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to verify Git objects for RID: " + rid, e);
        }
    }

    private static Set<ObjectId> resolveWantObjectIds(Repository repo, List<String> wantRefs) throws IOException {
        Set<ObjectId> wants = new HashSet<>();
        if (wantRefs == null || wantRefs.isEmpty()) {
            for (Ref ref : repo.getRefDatabase().getRefsByPrefix("refs/namespaces/")) {
                if (ref.getObjectId() != null) {
                    wants.add(ref.getObjectId());
                }
            }
            return wants;
        }
        for (String refName : wantRefs) {
            Ref ref = repo.exactRef(refName);
            if (ref != null && ref.getObjectId() != null) {
                wants.add(ref.getObjectId());
            }
        }
        return wants;
    }

    private static Set<ObjectId> parseHaveObjectIds(List<String> haveOids) {
        Set<ObjectId> haves = new HashSet<>();
        if (haveOids == null) {
            return haves;
        }
        for (String hex : haveOids) {
            if (hex != null && !hex.isBlank()) {
                haves.add(ObjectId.fromString(hex.trim()));
            }
        }
        return haves;
    }

    private static Repository openBareRepository(Path repoPath) throws IOException {
        return new FileRepositoryBuilder()
                .setGitDir(repoPath.toFile())
                .setBare()
                .setMustExist(true)
                .build();
    }
}

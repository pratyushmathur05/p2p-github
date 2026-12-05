package com.peerforge.cli.cmd;

import com.peerforge.cli.PeerForgeCli;
import com.peerforge.cli.client.ApiDtos;
import com.peerforge.cli.client.PeerForgeApiClient;
import com.peerforge.cli.client.PeerForgeApiException;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;
import picocli.CommandLine.Spec;

import java.io.PrintWriter;
import java.util.List;
import java.util.concurrent.Callable;

@Command(
        name = "repo",
        mixinStandardHelpOptions = true,
        description = "Manage repositories, refs, announcements, and P2P sync",
        subcommands = {
                RepoCommand.Create.class,
                RepoCommand.ListRepos.class,
                RepoCommand.Get.class,
                RepoCommand.Refs.class,
                RepoCommand.Announce.class,
                RepoCommand.Sync.class
        }
)
public class RepoCommand implements Runnable {

    @Spec
    private CommandSpec spec;

    @ParentCommand
    private PeerForgeCli root;

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    @Command(
            name = "create",
            mixinStandardHelpOptions = true,
            description = "Create a new repository and initialize bare Git storage"
    )
    public static class Create implements Callable<Integer> {

        @ParentCommand
        private RepoCommand parent;

        @Parameters(index = "0", paramLabel = "<name>", description = "Repository name")
        private String name;

        @Option(names = "--description", description = "Optional repository description")
        private String description;

        @Option(names = "--creator-peer-id", description = "Creator libp2p Peer ID (auto-detected from /api/v1/p2p/status if omitted)")
        private String creatorPeerId;

        @Option(names = "--nonce", description = "Optional RID derivation nonce")
        private String nonce;

        @Override
        public Integer call() {
            PeerForgeCli root = parent.root;
            PeerForgeApiClient client = root.createClient();

            String peerId = creatorPeerId;
            if (peerId == null || peerId.isBlank()) {
                try {
                    ApiDtos.P2PStatusDto status = client.getP2PStatus();
                    peerId = status != null ? status.peerId() : null;
                } catch (PeerForgeApiException e) {
                    throw new PeerForgeApiException(
                            "Unable to auto-detect creator Peer ID from /api/v1/p2p/status ("
                                    + e.getMessage() + "). Pass --creator-peer-id <peerId> explicitly.",
                            e);
                }
                if (peerId == null || peerId.isBlank()) {
                    throw new PeerForgeApiException(0,
                            "P2P node did not return a Peer ID. Pass --creator-peer-id <peerId> explicitly.");
                }
            }

            ApiDtos.RepositoryDto repo = client.createRepository(name, description, peerId, nonce);
            PrintWriter out = root.out();
            if (root.isJsonOutput()) {
                out.println(client.prettyJson(repo));
                return 0;
            }

            out.println("Repository created:");
            out.println("  RID:        " + repo.rid());
            out.println("  Name:       " + repo.name());
            out.println("  Creator:    " + repo.creatorPeerId());
            out.println("  Git Remote: " + client.getBaseUrl() + "/git/" + repo.rid() + ".git");
            return 0;
        }
    }

    @Command(
            name = "list",
            mixinStandardHelpOptions = true,
            description = "List repositories"
    )
    public static class ListRepos implements Callable<Integer> {

        @ParentCommand
        private RepoCommand parent;

        @Override
        public Integer call() {
            PeerForgeCli root = parent.root;
            PeerForgeApiClient client = root.createClient();
            List<ApiDtos.RepositoryDto> repos = client.listRepositories();
            PrintWriter out = root.out();

            if (root.isJsonOutput()) {
                out.println(client.prettyJson(repos));
                return 0;
            }

            if (repos.isEmpty()) {
                out.println("No repositories found.");
                return 0;
            }

            out.printf("%-64s  %-24s  %-52s  %s%n", "RID", "NAME", "CREATOR_PEER_ID", "CREATED_AT");
            for (ApiDtos.RepositoryDto r : repos) {
                out.printf("%-64s  %-24s  %-52s  %s%n",
                        safe(r.rid()),
                        truncate(safe(r.name()), 24),
                        safe(r.creatorPeerId()),
                        r.createdAt() != null ? r.createdAt().toString() : "");
            }
            return 0;
        }
    }

    @Command(
            name = "get",
            mixinStandardHelpOptions = true,
            description = "Get repository metadata by RID"
    )
    public static class Get implements Callable<Integer> {

        @ParentCommand
        private RepoCommand parent;

        @Parameters(index = "0", paramLabel = "<rid>", description = "64-character hex repository ID")
        private String rid;

        @Override
        public Integer call() {
            PeerForgeCli root = parent.root;
            PeerForgeApiClient client = root.createClient();
            ApiDtos.RepositoryDto repo = client.getRepository(rid);
            PrintWriter out = root.out();

            if (root.isJsonOutput()) {
                out.println(client.prettyJson(repo));
                return 0;
            }

            out.println("RID:         " + repo.rid());
            out.println("Name:        " + repo.name());
            out.println("Description: " + safe(repo.description()));
            out.println("Creator:     " + repo.creatorPeerId());
            out.println("Created At:  " + repo.createdAt());
            out.println("Updated At:  " + repo.updatedAt());
            out.println("Clone URL:   " + client.getBaseUrl() + "/git/" + repo.rid() + ".git");
            return 0;
        }
    }

    @Command(
            name = "refs",
            mixinStandardHelpOptions = true,
            description = "List peer-namespaced Git references for a repository"
    )
    public static class Refs implements Callable<Integer> {

        @ParentCommand
        private RepoCommand parent;

        @Parameters(index = "0", paramLabel = "<rid>", description = "64-character hex repository ID")
        private String rid;

        @Option(names = "--peer-id", description = "Optional Peer ID filter")
        private String peerId;

        @Override
        public Integer call() {
            PeerForgeCli root = parent.root;
            PeerForgeApiClient client = root.createClient();
            List<ApiDtos.GitRefDto> refs = client.listRefs(rid, peerId);
            PrintWriter out = root.out();

            if (root.isJsonOutput()) {
                out.println(client.prettyJson(refs));
                return 0;
            }

            if (refs.isEmpty()) {
                out.println("No references found.");
                return 0;
            }

            out.printf("%-52s  %-30s  %s%n", "PEER_ID", "REF_NAME", "OBJECT_ID");
            for (ApiDtos.GitRefDto ref : refs) {
                out.printf("%-52s  %-30s  %s%n",
                        safe(ref.peerId()), safe(ref.refName()), safe(ref.objectId()));
            }
            return 0;
        }
    }

    @Command(
            name = "announce",
            mixinStandardHelpOptions = true,
            description = "Sign sigref and publish repository announcement over GossipSub"
    )
    public static class Announce implements Callable<Integer> {

        @ParentCommand
        private RepoCommand parent;

        @Parameters(index = "0", paramLabel = "<rid>", description = "64-character hex repository ID")
        private String rid;

        @Override
        public Integer call() {
            PeerForgeCli root = parent.root;
            PeerForgeApiClient client = root.createClient();
            ApiDtos.AnnounceResultDto res = client.announceRepository(rid);
            PrintWriter out = root.out();

            if (root.isJsonOutput()) {
                out.println(client.prettyJson(res));
                return 0;
            }

            out.println("Repository announced:");
            out.println("  RID:         " + res.rid());
            out.println("  Peer ID:     " + res.peerId());
            out.println("  Refs Digest: " + res.refsDigest());
            out.println("  Ref Count:   " + res.refCount());
            return 0;
        }
    }

    @Command(
            name = "sync",
            mixinStandardHelpOptions = true,
            description = "Synchronize repository objects and refs from connected or specified peer"
    )
    public static class Sync implements Callable<Integer> {

        @ParentCommand
        private RepoCommand parent;

        @Parameters(index = "0", paramLabel = "<rid>", description = "64-character hex repository ID")
        private String rid;

        @Option(names = "--peer-id", description = "Optional target Peer ID")
        private String peerId;

        @Override
        public Integer call() {
            PeerForgeCli root = parent.root;
            PeerForgeApiClient client = root.createClient();
            ApiDtos.SyncResultDto res = client.syncRepository(rid, peerId);
            PrintWriter out = root.out();

            if (root.isJsonOutput()) {
                out.println(client.prettyJson(res));
                return 0;
            }

            out.println("Repository synchronized:");
            out.println("  RID:          " + res.rid());
            out.println("  Synced Peers: " + (res.syncedPeers() == null || res.syncedPeers().isEmpty()
                    ? "(none)"
                    : String.join(", ", res.syncedPeers())));
            out.println("  Refs Updated: " + res.refsUpdated());
            return 0;
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}

package com.peerforge.cli.cmd;

import com.peerforge.cli.PeerForgeCli;
import com.peerforge.cli.client.ApiDtos;
import com.peerforge.cli.client.PeerForgeApiClient;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.ParentCommand;
import picocli.CommandLine.Spec;

import java.io.PrintWriter;
import java.util.concurrent.Callable;

@Command(
        name = "p2p",
        mixinStandardHelpOptions = true,
        description = "Inspect local libp2p node status",
        subcommands = {
                P2PCommand.Status.class
        }
)
public class P2PCommand implements Runnable {

    @Spec
    private CommandSpec spec;

    @ParentCommand
    private PeerForgeCli root;

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    @Command(
            name = "status",
            mixinStandardHelpOptions = true,
            description = "Show local Peer ID, listen addresses, and connected peers"
    )
    public static class Status implements Callable<Integer> {

        @ParentCommand
        private P2PCommand parent;

        @Override
        public Integer call() {
            PeerForgeCli root = parent.root;
            PeerForgeApiClient client = root.createClient();
            ApiDtos.P2PStatusDto status = client.getP2PStatus();
            PrintWriter out = root.out();

            if (root.isJsonOutput()) {
                out.println(client.prettyJson(status));
                return 0;
            }

            out.println("Peer ID: " + status.peerId());
            out.println("Listen Addresses (" + (status.listenAddrs() == null ? 0 : status.listenAddrs().size()) + "):");
            if (status.listenAddrs() == null || status.listenAddrs().isEmpty()) {
                out.println("  (none)");
            } else {
                for (String addr : status.listenAddrs()) {
                    out.println("  " + addr);
                }
            }
            out.println("Connected Peers (" + (status.connectedPeers() == null ? 0 : status.connectedPeers().size()) + "):");
            if (status.connectedPeers() == null || status.connectedPeers().isEmpty()) {
                out.println("  (none)");
            } else {
                for (String peer : status.connectedPeers()) {
                    out.println("  " + peer);
                }
            }
            return 0;
        }
    }
}

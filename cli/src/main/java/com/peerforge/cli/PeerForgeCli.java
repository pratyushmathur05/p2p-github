package com.peerforge.cli;

import com.peerforge.cli.client.PeerForgeApiClient;
import com.peerforge.cli.cmd.AuthCommand;
import com.peerforge.cli.cmd.P2PCommand;
import com.peerforge.cli.cmd.RepoCommand;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.ScopeType;
import picocli.CommandLine.Spec;

import java.io.PrintWriter;

@Command(
        name = "peerforge",
        mixinStandardHelpOptions = true,
        version = "peerforge 0.1.0",
        description = "PeerForge decentralized Git hosting CLI",
        subcommands = {
                AuthCommand.class,
                P2PCommand.class,
                RepoCommand.class
        }
)
public class PeerForgeCli implements Runnable {

    private static final String DEFAULT_API_URL = "http://localhost:8080";

    @Spec
    private CommandSpec spec;

    @Option(
            names = "--api-url",
            scope = ScopeType.INHERIT,
            description = "PeerForge backend base URL (default: PEERFORGE_API_URL or http://localhost:8080)"
    )
    private String apiUrl;

    @Option(
            names = "--token",
            scope = ScopeType.INHERIT,
            description = "JWT Bearer token (default: PEERFORGE_TOKEN)"
    )
    private String token;

    @Option(
            names = "--json",
            scope = ScopeType.INHERIT,
            description = "Print raw JSON output"
    )
    private boolean jsonOutput;

    public static void main(String[] args) {
        int exitCode = buildCommandLine().execute(args);
        System.exit(exitCode);
    }

    public static CommandLine buildCommandLine() {
        CommandLine cmd = new CommandLine(new PeerForgeCli());
        cmd.setExecutionExceptionHandler((ex, commandLine, parseResult) -> {
            PrintWriter err = commandLine.getErr();
            err.println("Error: " + ex.getMessage());
            return commandLine.getCommandSpec().exitCodeOnExecutionException();
        });
        cmd.setParameterExceptionHandler((ex, args) -> {
            PrintWriter err = ex.getCommandLine().getErr();
            err.println("Error: " + ex.getMessage());
            if (!CommandLine.UnmatchedArgumentException.printSuggestions(ex, err)) {
                ex.getCommandLine().usage(err);
            }
            return ex.getCommandLine().getCommandSpec().exitCodeOnInvalidInput();
        });
        return cmd;
    }

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    public PeerForgeApiClient createClient() {
        String resolvedUrl = apiUrl;
        if (resolvedUrl == null || resolvedUrl.isBlank()) {
            String envUrl = System.getenv("PEERFORGE_API_URL");
            resolvedUrl = (envUrl != null && !envUrl.isBlank()) ? envUrl : DEFAULT_API_URL;
        }
        String resolvedToken = token;
        if (resolvedToken == null || resolvedToken.isBlank()) {
            resolvedToken = System.getenv("PEERFORGE_TOKEN");
        }
        return new PeerForgeApiClient(resolvedUrl, resolvedToken);
    }

    public boolean isJsonOutput() {
        return jsonOutput;
    }

    public PrintWriter out() {
        return spec.commandLine().getOut();
    }
}

package com.peerforge.cli.cmd;

import com.peerforge.cli.PeerForgeCli;
import com.peerforge.cli.client.ApiDtos;
import com.peerforge.cli.client.PeerForgeApiClient;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;
import picocli.CommandLine.Spec;

import java.io.PrintWriter;
import java.util.concurrent.Callable;

@Command(
        name = "auth",
        mixinStandardHelpOptions = true,
        description = "Register and authenticate with the PeerForge backend",
        subcommands = {
                AuthCommand.Register.class,
                AuthCommand.Login.class
        }
)
public class AuthCommand implements Runnable {

    @Spec
    private CommandSpec spec;

    @ParentCommand
    private PeerForgeCli root;

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    @Command(
            name = "register",
            mixinStandardHelpOptions = true,
            description = "Register a new PeerForge user account"
    )
    public static class Register implements Callable<Integer> {

        @ParentCommand
        private AuthCommand parent;

        @Option(names = {"-u", "--username"}, required = true, description = "Username")
        private String username;

        @Option(names = {"-p", "--password"}, required = true, description = "Password")
        private String password;

        @Override
        public Integer call() {
            PeerForgeCli root = parent.root;
            PeerForgeApiClient client = root.createClient();
            ApiDtos.UserProfileDto profile = client.register(username, password);
            PrintWriter out = root.out();
            if (root.isJsonOutput()) {
                out.println(client.prettyJson(profile));
                return 0;
            }
            out.println("User registered:");
            out.println("  Username: " + profile.username());
            out.println("  Role:     " + profile.role());
            return 0;
        }
    }

    @Command(
            name = "login",
            mixinStandardHelpOptions = true,
            description = "Authenticate and obtain a JWT Bearer token"
    )
    public static class Login implements Callable<Integer> {

        @ParentCommand
        private AuthCommand parent;

        @Option(names = {"-u", "--username"}, required = true, description = "Username")
        private String username;

        @Option(names = {"-p", "--password"}, required = true, description = "Password")
        private String password;

        @Override
        public Integer call() {
            PeerForgeCli root = parent.root;
            PeerForgeApiClient client = root.createClient();
            ApiDtos.AuthTokenDto auth = client.login(username, password);
            PrintWriter out = root.out();
            if (root.isJsonOutput()) {
                out.println(client.prettyJson(auth));
                return 0;
            }
            out.println("Authenticated as " + auth.username() + " (expires in " + auth.expiresIn() + "s)");
            out.println("Token: " + auth.token());
            out.println("Set PEERFORGE_TOKEN to use it automatically:");
            out.println("  PowerShell: $env:PEERFORGE_TOKEN=\"" + auth.token() + "\"");
            out.println("  Bash/Zsh:   export PEERFORGE_TOKEN=\"" + auth.token() + "\"");
            return 0;
        }
    }
}

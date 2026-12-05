import cn.infnetwork.easybuildai.lib.commandSystem.CommandRunnerSystem;
import cn.infnetwork.easybuildai.lib.commandSystem.CommandSystem;
import cn.infnetwork.easybuildai.pairing.PairingCommands;
import cn.infnetwork.easybuildai.pairing.PairingHttp;
import cn.infnetwork.easybuildai.pairing.PairingService;
import cn.infnetwork.easybuildai.pairing.PairingKeyStore;
import cn.infnetwork.easybuildai.construction.BuildDatabase;
import java.util.concurrent.CompletableFuture;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

class PairingHarness {
    public static void main(String[] args) throws Exception {
        var clock = new TestClock();
        var player = UUID.randomUUID();
        var serverId = UUID.fromString(args[3]);
        var storage = Path.of(args[2]).resolve("bindings.properties");
        var path = storage.resolveSibling("test.db");
        try (var database = new BuildDatabase(path)) {
            var service = new PairingService(serverId, args[1], new PairingKeyStore(database, storage), clock);
            var commands = new CommandSystem();
            commands.register(new PairingCommands(args[1], service, action -> CompletableFuture.completedFuture(action.invoke()), action -> action.invoke()));
            commands.finalize(new CommandRunnerSystem());
            var pending = new java.util.concurrent.atomic.AtomicReference<PairingService.Confirmation>();
            try (var server = new PairingHttp(Integer.parseInt(args[0]), service,
                    confirmation -> { pending.set(confirmation); return kotlin.Unit.INSTANCE; },
                    connected -> kotlin.Unit.INSTANCE)) {
                System.out.println(player);
                var input = new BufferedReader(new InputStreamReader(System.in));
                for (String line; (line = input.readLine()) != null;) {
                    switch (line) {
                        case "invite" -> System.out.println(service.invite(player));
                        case "wrong-player" -> System.out.println(service.confirm(UUID.randomUUID(), pending.get().getRequest()));
                        case "confirm" -> System.out.println(service.confirm(player, pending.get().getRequest()));
                        case "expire" -> { clock.advance(); System.out.println("ok"); }
                        case "persisted" -> {
                            try (var reopened = new BuildDatabase(path)) {
                                System.out.println(new PairingKeyStore(reopened, storage).binding(player) != null);
                            }
                        }
                        case "revoke" -> { service.revoke(player); System.out.println("ok"); }
                        default -> {
                            String[] fields = line.split(" ");
                            if (fields.length != 3 || !fields[0].equals("restart-check")) {
                                throw new IllegalArgumentException();
                            }
                            var restarted = new PairingService(serverId, args[1], new PairingKeyStore(database, storage), clock);
                            System.out.println(restarted.authenticate(fields[1], fields[2], "connect") == null);
                        }
                    }
                }
            }
        }
    }

    private static final class TestClock extends Clock {
        private volatile Instant now = Instant.now();
        void advance() { now = now.plus(Duration.ofMinutes(4)); }
        public Instant instant() { return now; }
        public ZoneId getZone() { return ZoneId.of("UTC"); }
        public Clock withZone(ZoneId zone) { return this; }
    }
}

import cn.infnetwork.easybuildai.api.BuildRegion;
import cn.infnetwork.easybuildai.construction.*;
import cn.infnetwork.easybuildai.session.*;
import org.jetbrains.exposed.sql.Database;
import org.jetbrains.exposed.sql.transactions.ThreadLocalTransactionManager;
import cn.infnetwork.easybuildai.pairing.*;
import cn.infnetwork.easybuildai.lib.gson.*;
import java.nio.file.Path;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.*;
import java.io.*;

class ConstructionHarness {
    public static void main(String[] args) throws Exception {
        var root = Path.of(args[0]);
        var serverId = UUID.randomUUID();
        var actor = UUID.randomUUID();
        String address = args[1];
        var database = new BuildDatabase(Database.Companion.connect("jdbc:postgresql://" + args[2], "org.postgresql.Driver", "ebai_test", "", connection -> kotlin.Unit.INSTANCE,
            null, new org.jetbrains.exposed.jdbc.ExposedConnectionImpl(), db -> new ThreadLocalTransactionManager(db, null)));
        try (var store = new SessionStore(root.resolve("sessions.properties"), database)) {
            var pairing = new PairingService(serverId, address, new PairingKeyStore(database, root.resolve("keys.properties")), Clock.systemUTC());
            var session = store.create(actor, serverId, UUID.randomUUID(), new BuildRegion(0, 0, 0, 31, 15, 23));
            var operations = new BuildOperations(store);
            var compiler = new PlanCompiler(32768, 64);
            var io = Executors.newSingleThreadExecutor();
            var ticking = Executors.newSingleThreadScheduledExecutor();
            var cells = new ConcurrentHashMap<String, String>();
            var world = new WorldAccess() {
                public String canonical(String state) {
                    if (!state.matches("minecraft:(stone|dirt|air|oak_log\\[axis=x\\])")) throw new IllegalArgumentException("Invalid block state");
                    return state;
                }
                public void validate(BuildSession s) {}
                public ObservedBlock read(BuildSession s, Voxel b) { return new ObservedBlock(cells.getOrDefault(b.key(), "minecraft:air"), false); }
                public String write(BuildSession s, Voxel b, String state) { cells.put(b.key(), state); return state; }
                public void release() {}
            };
            var engine = new BuildEngine(store, world, io, (task, s) -> CompletableFuture.completedFuture(kotlin.Unit.INSTANCE),
                2, 1000000L, (task, s) -> kotlin.Unit.INSTANCE);
            engine.recover();
            ticking.scheduleAtFixedRate(engine::tick, 0, 5, TimeUnit.MILLISECONDS);
            var pending = new java.util.concurrent.atomic.AtomicReference<PairingService.Confirmation>();
            try (var http = new PairingHttp(Integer.parseInt(args[3]), pairing,
                    c -> { pending.set(c); return kotlin.Unit.INSTANCE; }, p -> kotlin.Unit.INSTANCE,
                    (player, sid, request, raw, credential) -> {
                        if (!credential.equals(pairing.binding(player))) throw new IllegalArgumentException("Revoked");
                        var input = JsonParser.parseString(raw).getAsJsonObject();
                        String action = input.get("action").getAsString();
                        var own = operations.access(player, sid, false);
                        java.util.function.Supplier<JsonObject> operation = () -> switch (action) {
                            case "plan" -> operations.plan(compiler.compile(own, input.getAsJsonObject("plan"), world::canonical));
                            case "execute" -> operations.execute(own, player, UUID.fromString(input.get("plan_id").getAsString()));
                            case "finish" -> throw new IllegalArgumentException("Finish is only available in Minecraft");
                            case "commit" -> operations.commit(own, player, input.get("message").getAsString());
                            case "restore" -> operations.restore(own, player, UUID.fromString(input.get("commit_id").getAsString()));
                            case "rollback" -> operations.rollback(own, player, UUID.fromString(input.get("task_id").getAsString()));
                            case "history" -> new JsonObject();
                            default -> operations.status(sid);
                        };
                        if (action.equals("session") || action.equals("status") || action.equals("history")) return operation.get().toString();
                        return operations.retry(player, sid, action, request, SignedRequest.INSTANCE.digest(raw), operation::get).toString();
                    })) {
                System.out.println(actor + " " + session.getId());
                var input = new BufferedReader(new InputStreamReader(System.in));
                for (String line; (line = input.readLine()) != null;) {
                    switch (line) {
                        case "invite" -> System.out.println(pairing.invite(actor));
                        case "confirm" -> System.out.println(pairing.confirm(actor, pending.get().getRequest()));
                        case "cells" -> System.out.println(cells.size());
                        case "tasks" -> System.out.println(operations.tasks(session.getId()).size());
                        default -> throw new IllegalArgumentException();
                    }
                }
            } finally {
                ticking.shutdownNow(); ticking.awaitTermination(2, TimeUnit.SECONDS);
                engine.close(); io.shutdown(); io.awaitTermination(5, TimeUnit.SECONDS);
                database.transaction(() -> { operations.delete(session.getId(), "integration"); return kotlin.Unit.INSTANCE; });
            }
        }
    }
}

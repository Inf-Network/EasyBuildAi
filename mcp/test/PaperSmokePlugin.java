import cn.infnetwork.easybuildai.api.BuildRegion;
import cn.infnetwork.easybuildai.construction.*;
import cn.infnetwork.easybuildai.session.*;
import org.jetbrains.exposed.sql.Database;
import org.jetbrains.exposed.sql.transactions.ThreadLocalTransactionManager;
import com.sk89q.worldedit.extent.clipboard.io.BuiltInClipboardFormat;
import com.sk89q.worldedit.math.BlockVector3;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

public final class PaperSmokePlugin extends JavaPlugin {
    private SessionStore store;
    private BuildEngine engine;
    private ExecutorService io;
    private BuildOperations operations;
    private BuildSession session;
    private UUID checkpoint;
    private int stage;
    private int ticks;
    @Override public void onEnable() {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try { start(); } catch (Exception failure) { fail(failure); }
        }, 20);
    }
    private void start() throws Exception {
        var database = new BuildDatabase(Database.Companion.connect("jdbc:postgresql://" + System.getProperty("ebai.test.db"), "org.postgresql.Driver", "ebai_test", "", connection -> kotlin.Unit.INSTANCE,
            null, new org.jetbrains.exposed.jdbc.ExposedConnectionImpl(), db -> new ThreadLocalTransactionManager(db, null)));
        store = new SessionStore(getDataFolder().toPath().resolve("legacy.properties"), database);
        operations = new BuildOperations(store);
        var world = Bukkit.getWorlds().getFirst();
        session = store.create(UUID.randomUUID(), UUID.randomUUID(), world.getUID(), new BuildRegion(0, 128, 0, 7, 135, 7));
        check(session != null, "create session");
        io = Executors.newSingleThreadExecutor();
        engine = new BuildEngine(store, new BukkitWorldAccess(this, new RegionLimits(256, 1000000)), io,
            (task, s) -> CompletableFuture.completedFuture(kotlin.Unit.INSTANCE), 1, 3000000L,
            (task, s) -> kotlin.Unit.INSTANCE);
        engine.recover();
        try (var stream = Files.newInputStream(Path.of(System.getProperty("ebai.test.schem")));
             var reader = BuiltInClipboardFormat.SPONGE_V3_SCHEMATIC.getReader(stream)) {
            var clipboard = reader.read();
            check(clipboard.getDimensions().equals(BlockVector3.at(5, 2, 3)), "WorldEdit schematic dimensions");
            check(clipboard.getBlock(BlockVector3.at(2, 1, 1)).getAsString().equals("minecraft:oak_log[axis=x]"), "WorldEdit schematic block state");
        }
        plan(List.of(new Voxel(0, 0, 0, "minecraft:stone"), new Voxel(1, 0, 0, "minecraft:oak_log[axis=x]")));
        new BukkitRunnable() {
            @Override public void run() {
                try {
                    if (++ticks > 1200) throw new IllegalStateException("Smoke test timed out at stage " + stage);
                    engine.tick();
                    if (stage == 4 && world.getBlockAt(21, 128, 0).getType() == Material.STONE) {
                        operations.finish(session.getPlayer(), session.getId()); stage = 5;
                    }
                    if (store.busy(session.getId())) return;
                    switch (stage) {
                        case 0 -> {
                            check(world.getBlockAt(0,128,0).getType()==Material.STONE, "first batch stone");
                            check(world.getBlockAt(1,128,0).getBlockData().getAsString().equals("minecraft:oak_log[axis=x]"), "block state");
                            checkpoint=UUID.fromString(operations.commit(session,session.getPlayer(),"first").get("commit_id").getAsString());
                            plan(List.of(new Voxel(0,0,0,"minecraft:dirt"),new Voxel(2,0,0,"minecraft:stone"))); stage=1;
                        }
                        case 1 -> {
                            operations.commit(session,session.getPlayer(),"second");
                            world.getBlockAt(0,128,0).setType(Material.GOLD_BLOCK,false);
                            operations.finish(session.getPlayer(), session.getId());
                            operations.restore(store.find(session.getId()),session.getPlayer(),checkpoint); stage=2;
                        }
                        case 2 -> {
                            check(world.getBlockAt(0,128,0).getType()==Material.GOLD_BLOCK,"manual change preserved");
                            check(world.getBlockAt(2,128,0).getType()==Material.AIR,"later added block removed");
                            check(operations.tasks(session.getId()).getLast().getConflicts()==1,"conflict reported");
                            // A new session checks whole-plan preflight against a protected command block.
                            session=store.create(UUID.randomUUID(),UUID.randomUUID(),world.getUID(),new BuildRegion(16,128,0,23,135,7));
                            world.getBlockAt(17,128,0).setType(Material.COMMAND_BLOCK,false);
                            plan(List.of(new Voxel(0,0,0,"minecraft:stone"),new Voxel(1,0,0,"minecraft:stone")));stage=3;
                        }
                        case 3 -> {
                            check(operations.tasks(session.getId()).getLast().getState().equals("FAILED"),"protected block entity rejected");
                            check(world.getBlockAt(16,128,0).getType()==Material.AIR,"preflight zero writes");
                            plan(List.of(new Voxel(5,0,0,"minecraft:stone"),new Voxel(6,0,0,"minecraft:dirt")));stage=4;
                        }
                        case 5 -> {
                            check(world.getBlockAt(22,128,0).getType()==Material.AIR,"finish stopped later batch");
                            check(store.find(session.getId()).getState().equals("CLOSED"),"finish closed session");
                            getLogger().info("EBAI_P3_PAPER_SMOKE_PASS");cancel();Bukkit.shutdown();
                        }
                        default -> { }
                    }
                } catch (Exception failure) { cancel(); fail(failure); }
            }
        }.runTaskTimer(this, 1, 1);
    }
    private void plan(List<Voxel> blocks) {
        var p=new Plan(UUID.randomUUID(),session.getId(),blocks,1);operations.plan(p);operations.execute(session,session.getPlayer(),p.getId());
    }
    private static void check(boolean value,String message) { if(!value) throw new IllegalStateException(message); }
    private void fail(Exception failure) { getLogger().severe("EBAI_P3_PAPER_SMOKE_FAIL: "+failure);failure.printStackTrace();Bukkit.shutdown(); }
    @Override public void onDisable() {
        if(engine!=null)engine.close();
        if(io!=null) { io.shutdown();try{io.awaitTermination(5,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();} }
        if(store!=null)store.close();
    }
}

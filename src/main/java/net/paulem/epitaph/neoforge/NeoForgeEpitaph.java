package net.paulem.epitaph.neoforge;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModLoadingContext;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.paulem.epitaph.common.Epitaph;
import net.paulem.epitaph.common.EpitaphCommand;
import net.paulem.epitaph.common.EpitaphConfig;
import net.paulem.epitaph.common.loop.EchoStore;
import net.paulem.epitaph.common.loop.Recorder;
import net.paulem.epitaph.common.loop.TimeLoopScheduler;
import net.paulem.epitaph.common.timeline.TimelineAction;
import net.paulem.epitaph.common.voice.EpitaphVoice;
import net.paulem.epitaph.common.wrapper.LoggerWrapper;
import net.paulem.epitaph.neoforge.logger.NeoForgeLoggerWrapper;
import net.paulem.epitaph.neoforge.loop.NeoForgeLoopContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

@Mod(NeoForgeEpitaph.MOD_ID)
public final class NeoForgeEpitaph implements Epitaph<NeoForgeEpitaph> {
    public static final String MOD_ID = "epitaph";
    private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    private final LoggerWrapper loggerWrapper = new NeoForgeLoggerWrapper(LOGGER);

    private TimeLoopScheduler<ServerPlayer, ServerPlayer> scheduler;
    private NeoForgeLoopContext context;

    public NeoForgeEpitaph(IEventBus modBus, ModContainer container) {
        NeoForge.EVENT_BUS.addListener(this::onServerStarted);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.addListener(this::onServerTick);
        NeoForge.EVENT_BUS.addListener(this::onPlayerLoggedIn);
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onBlockBreak);
        NeoForge.EVENT_BUS.addListener(this::onRightClickBlock);
        NeoForge.EVENT_BUS.addListener(this::onRightClickItem);
        NeoForge.EVENT_BUS.addListener(this::onEntityJoin);
        NeoForge.EVENT_BUS.addListener(this::onLivingDamage);
        NeoForge.EVENT_BUS.addListener(this::onLivingDeath);
        NeoForge.EVENT_BUS.addListener(this::onChat);
        NeoForge.EVENT_BUS.addListener(this::onItemPickup);
        logger().info("Initializing Epitaph for NeoForge 1.21.1");
    }

    private void onServerStarted(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        EpitaphConfig config = new EpitaphConfig(FMLPaths.CONFIGDIR.get().resolve(MOD_ID + ".properties"), logger());
        EchoStore store = new EchoStore(server.getWorldPath(LevelResource.ROOT).resolve(MOD_ID), logger());
        context = new NeoForgeLoopContext(server);
        scheduler = new TimeLoopScheduler<>(context, logger(), config, store);
        EpitaphVoice.setSink(scheduler.recorder()::voice);
    }

    private void onServerStopping(ServerStoppingEvent event) {
        if (scheduler != null) {
            scheduler.shutdown();
            scheduler = null;
            context = null;
        }
        EpitaphVoice.setSink((player, opus, nanoTime) -> {});
        EpitaphVoice.setBridge(net.paulem.epitaph.common.voice.VoiceBridge.NOOP);
        logger().info("Epitaph disabled!");
    }

    private void onServerTick(ServerTickEvent.Post event) {
        if (scheduler != null) {
            context.removeLeftovers();
            scheduler.tick();
        }
    }

    private void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (context != null && event.getEntity() instanceof ServerPlayer player) {
            context.syncEchoesTo(player);
        }
    }

    private Recorder<ServerPlayer, ServerPlayer> recorder() {
        return scheduler == null ? null : scheduler.recorder();
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal(EpitaphCommand.NAME)
                .requires(source -> source.hasPermission(2));
        for (String sub : EpitaphCommand.SUBCOMMANDS) {
            LiteralArgumentBuilder<CommandSourceStack> node = Commands.literal(sub)
                    .executes(context -> run(context.getSource(), sub, null));
            if (sub.equals("pickup")) {
                for (String value : EpitaphCommand.SWITCHES) {
                    node.then(Commands.literal(value).executes(context -> run(context.getSource(), sub, value)));
                }
            }
            root.then(node);
        }
        event.getDispatcher().register(root);
    }

    private int run(CommandSourceStack source, String sub, String value) {
        String language = source.getEntity() instanceof ServerPlayer player
                ? player.clientInformation().language() : null;
        String answer = EpitaphCommand.run(scheduler, language, sub, value);
        boolean changes = !sub.equals("status") && (!sub.equals("pickup") || value != null);
        source.sendSuccess(() -> Component.literal(answer), changes);
        return 1;
    }

    private void onBlockBreak(BlockEvent.BreakEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player) || !(event.getLevel() instanceof ServerLevel level)) return;
        Recorder<ServerPlayer, ServerPlayer> recorder = recorder();
        if (recorder == null) return;
        var blockPos = NeoForgeLoopContext.fromMc(level, event.getPos());
        Object before = context.snapshotBlock(blockPos);
        boolean drops = !player.isCreative() && player.hasCorrectToolForDrops(event.getState());
        recorder.blockBreak(player.getUUID(), blockPos, before, player.getMainHandItem().copy(), drops);
        List<net.paulem.epitaph.common.timeline.BlockPos> neighbours = new ArrayList<>(blockPos.around());
        neighbours.remove(blockPos);
        recorder.watch(player.getUUID(), neighbours);
    }

    private void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !(event.getLevel() instanceof ServerLevel level)) return;
        Recorder<ServerPlayer, ServerPlayer> recorder = recorder();
        if (recorder == null) return;
        var watched = new ArrayList<>(NeoForgeLoopContext.fromMc(level, event.getPos()).around());
        watched.addAll(NeoForgeLoopContext.fromMc(level, event.getPos().relative(event.getFace())).around());
        recorder.watch(player.getUUID(), watched);
    }

private void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
    if (!(event.getEntity() instanceof ServerPlayer player)
            || !(event.getLevel() instanceof ServerLevel level)) return;

    Recorder<ServerPlayer, ServerPlayer> recorder = recorder();
    if (recorder == null) return;

    var watched = new ArrayList<>(
            NeoForgeLoopContext.fromMc(level, event.getPos()).around()
    );
    watched.addAll(
            NeoForgeLoopContext.fromMc(
                    level,
                    event.getPos().relative(event.getFace())
            ).around()
    );

    recorder.watch(player.getUUID(), watched);
}

private void onRightClickItem(PlayerInteractEvent.RightClickItem event) {
    if (!(event.getEntity() instanceof ServerPlayer player)
            || !(event.getLevel() instanceof ServerLevel level)) return;

    Recorder<ServerPlayer, ServerPlayer> recorder = recorder();
    if (recorder == null) return;

    HitResult hit = player.pick(5.0, 0f, true);
    if (hit instanceof BlockHitResult blockHit) {
        recorder.watch(
                player.getUUID(),
                NeoForgeLoopContext.fromMc(level, blockHit.getBlockPos()).around()
        );
    }
}

private void onEntityJoin(EntityJoinLevelEvent event) {
    if (!(event.getLevel() instanceof ServerLevel)) return;

    if (context != null) {
        context.onEntityLoad(event.getEntity());
    }

    Recorder<ServerPlayer, ServerPlayer> recorder = recorder();
    if (recorder != null && event.getEntity() instanceof ItemEntity item
            && item.getOwner() instanceof ServerPlayer thrower) {

        Vec3 motion = item.getDeltaMovement();
        recorder.action(thrower.getUUID(), new TimelineAction.ItemDrop(
                item.getItem().copy(),
                item.getX(),
                item.getY(),
                item.getZ(),
                motion.x,
                motion.y,
                motion.z
        ));
    }
}

private void onLivingDamage(LivingDamageEvent.Post event) {
    Recorder<ServerPlayer, ServerPlayer> recorder = recorder();

    if (recorder != null
            && event.getEntity() instanceof ServerPlayer player
            && event.getNewDamage() > 0) {
        recorder.action(player.getUUID(), new TimelineAction.Hurt());
    }
}

private void onLivingDeath(LivingDeathEvent event) {
    Recorder<ServerPlayer, ServerPlayer> recorder = recorder();

    if (recorder == null
            || !(event.getEntity() instanceof ServerPlayer player)) return;

    List<Object> drops = new ArrayList<>();

    for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
        ItemStack stack = player.getInventory().getItem(slot);

        if (!stack.isEmpty()) {
            drops.add(stack.copy());
        }
    }

    recorder.action(player.getUUID(), new TimelineAction.Death(drops));
}

private void onChat(ServerChatEvent event) {
    Recorder<ServerPlayer, ServerPlayer> recorder = recorder();

    if (recorder != null) {
        recorder.action(
                event.getPlayer().getUUID(),
                new TimelineAction.Chat(event.getRawText())
        );
    }
}

private void onItemPickup(ItemEntityPickupEvent.Post event) {
    Recorder<ServerPlayer, ServerPlayer> recorder = recorder();

    if (recorder == null
            || !(event.getPlayer() instanceof ServerPlayer player)) return;

    ItemStack original = event.getOriginalStack();
    int picked = original.getCount() - event.getCurrentStack().getCount();

    if (picked > 0) {
        ItemStack stack = original.copyWithCount(picked);
        recorder.action(
                player.getUUID(),
                new TimelineAction.ItemPickup(stack, picked)
        );
    }
}

@Override
public NeoForgeEpitaph get() {
    return this;
}

@Override
public LoggerWrapper logger() {
    return loggerWrapper;
}

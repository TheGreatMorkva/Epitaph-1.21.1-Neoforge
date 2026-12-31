package net.paulem.epitaph.neoforge.loop;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.Container;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import net.minecraft.world.phys.AABB;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.paulem.epitaph.common.Messages;
import net.paulem.epitaph.common.Texts;
import net.paulem.epitaph.common.loop.LoopContext;
import net.paulem.epitaph.common.timeline.BlockPos;
import net.paulem.epitaph.common.timeline.EchoPose;
import net.paulem.epitaph.common.timeline.Equipment;
import net.paulem.epitaph.common.timeline.Frame;
import net.paulem.epitaph.common.timeline.SkinProfile;
import net.paulem.epitaph.common.timeline.Timeline;
import net.paulem.epitaph.common.timeline.TimelineAction;
import net.paulem.epitaph.neoforge.NeoForgeCompat;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.nio.charset.StandardCharsets;

public class NeoForgeLoopContext implements LoopContext<ServerPlayer, ServerPlayer> {
    private static final EquipmentSlot[] SLOTS = {
            EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND, EquipmentSlot.HEAD,
            EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    private final MinecraftServer server;
    private static final int SWING_TICKS = 6;

    /** Tag for chunk-saved copies */
    private static final String ECHO_TAG = "epitaph_echo";
    private static final byte DEATH_EVENT = 3;
    private static final byte POOF_EVENT = 60;

    private final Map<UUID, Integer> swingAge = new HashMap<>();
    private final Set<ServerPlayer> echoes = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Entity> leftovers = new ArrayList<>();

    public NeoForgeLoopContext(MinecraftServer server) {
        this.server = server;
    }

    /** Send active echo profiles to a player who joined after the echoes spawned. */
    public void syncEchoesTo(ServerPlayer viewer) {
        for (ServerPlayer echo : echoes) {
            viewer.connection.send(net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
                    .createPlayerInitializing(List.of(echo)));
        }
    }

    @Override
    public Collection<ServerPlayer> players() {
        return new ArrayList<>(server.getPlayerList().getPlayers());
    }

    @Override
    public UUID uuid(ServerPlayer player) {
        return player.getUUID();
    }

    @Override
    public String name(ServerPlayer player) {
        return player.getGameProfile().getName();
    }

    @Override
    public Object profile(ServerPlayer player) {
        return player.getGameProfile();
    }

    @Override
    public Frame capture(ServerPlayer player, Equipment lastEquipment) {
        boolean present = !player.isDeadOrDying() && !player.isSpectator();
        List<TimelineAction> actions = new ArrayList<>();

        // No swing event: count per swing duration
        int since = swingAge.merge(player.getUUID(), 1, Integer::sum);
        if (NeoForgeCompat.isSwinging(player) && since >= SWING_TICKS) {
            actions.add(new TimelineAction.Swing(false));
            swingAge.put(player.getUUID(), 0);
        }

        return new Frame(
                present,
                worldKey(player.level()),
                player.getX(), player.getY(), player.getZ(),
                player.getYRot(), player.getXRot(), player.getYHeadRot(),
                poseOf(player.getPose()),
                changedEquipment(player, lastEquipment),
                actions
        );
    }

    private static EchoPose poseOf(Pose pose) {
        return switch (pose) {
            case CROUCHING -> EchoPose.CROUCHING;
            case SWIMMING -> EchoPose.SWIMMING;
            case FALL_FLYING -> EchoPose.FALL_FLYING;
            case SLEEPING -> EchoPose.SLEEPING;
            default -> EchoPose.STANDING;
        };
    }

    private static Equipment changedEquipment(ServerPlayer player, Equipment last) {
        Equipment current = new Equipment();
        boolean changed = last == null;

        for (int i = 0; i < SLOTS.length; i++) {
            ItemStack stack = player.getItemBySlot(SLOTS[i]).copy();
            current.slots()[i] = stack;
            if (!changed && !ItemStack.matches(stack, (ItemStack) last.slots()[i])) {
                changed = true;
            }
        }
        return changed ? current : null;
    }

    @Override
    public boolean isLoaded(Frame frame) {
        ServerLevel level = level(frame.world());
        return level.hasChunkAt(new net.minecraft.core.BlockPos(
                net.minecraft.util.Mth.floor(frame.x()), level.getMinBuildHeight(), net.minecraft.util.Mth.floor(frame.z())));
    }

    @Override
    public ServerPlayer spawnEcho(Timeline timeline, Frame frame) {
        ServerLevel level = level(frame.world());
        // 1.21.1 has no Mannequin entity. A NeoForge FakePlayer gives us the
        // real player model, skin/profile, equipment slots and player poses.
        GameProfile source = (GameProfile) timeline.profile();
        UUID echoId = UUID.nameUUIDFromBytes((timeline.owner() + ":epitaph:" + timeline.loop())
                .getBytes(StandardCharsets.UTF_8));
        GameProfile echoProfile = new GameProfile(echoId, source.getName());
        source.getProperties().asMap().forEach((key, values) -> values.forEach(value -> echoProfile.getProperties().put(key, value)));
        ServerPlayer echo = FakePlayerFactory.get(level, echoProfile);
        var clientInfo = echo.clientInformation();
        echo.updateOptions(new net.minecraft.server.level.ClientInformation(
                clientInfo.language(), clientInfo.viewDistance(), clientInfo.chatVisibility(),
                clientInfo.chatColors(), clientInfo.modelCustomisation(), clientInfo.mainHand(),
                clientInfo.textFilteringEnabled(), false));
        echo.setNoGravity(true);
        echo.setInvulnerable(true);
        echo.setSilent(true);
        echo.setCustomNameVisible(false);
        echo.setYRot(frame.yaw());
        echo.setXRot(frame.pitch());
        echo.setYHeadRot(frame.headYaw());
        echo.setYBodyRot(frame.yaw());
        echo.addTag(ECHO_TAG);
        echoes.add(echo);

        // Player entities use the player-specific insertion path. The info
        // packet must arrive first so clients can resolve the skin profile.
        for (ServerPlayer viewer : server.getPlayerList().getPlayers()) {
            viewer.connection.send(net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(echo)));
        }
        level.addNewPlayer(echo);
        return echo;
    }

    @Override
    public boolean isAlive(ServerPlayer echo) {
        return !echo.isRemoved();
    }

    /** Frozen chunk copy: discard next tick */
    public void onEntityLoad(Entity entity) {
        if (entity instanceof ServerPlayer echo && !echoes.contains(echo) && NeoForgeCompat.hasTag(echo, ECHO_TAG)) {
            leftovers.add(echo);
        }
    }

    public void removeLeftovers() {
        if (!leftovers.isEmpty()) {
            leftovers.forEach(Entity::discard);
            leftovers.clear();
        }
    }

    @Override
    public void applyFrame(ServerPlayer echo, Frame frame) {
        ServerLevel target = level(frame.world());
        if (echo.level() != target) {
            echo.teleportTo(target, frame.x(), frame.y(), frame.z(), java.util.Set.of(), frame.yaw(), frame.pitch());
        } else {
            echo.snapTo(frame.x(), frame.y(), frame.z(), frame.yaw(), frame.pitch());
        }
        echo.setYHeadRot(frame.headYaw());
        echo.setYBodyRot(frame.yaw());
        echo.setPose(switch (frame.pose()) {
            case CROUCHING -> Pose.CROUCHING;
            case SWIMMING -> Pose.SWIMMING;
            case FALL_FLYING -> Pose.FALL_FLYING;
            case SLEEPING -> Pose.SLEEPING;
            case STANDING -> Pose.STANDING;
        });
        Equipment equipment = frame.equipment();
        if (equipment != null) {
            for (int i = 0; i < SLOTS.length; i++) {
                echo.setItemSlot(SLOTS[i], ((ItemStack) equipment.slots()[i]).copy());
            }
        }
    }

    @Override
    public List<Object> perform(ServerPlayer echo, Timeline timeline, TimelineAction action) {
        ServerLevel level = echo == null ? null : (ServerLevel) echo.level();
        List<Object> dropped = new ArrayList<>();

        switch (action) {
            case TimelineAction.Swing swing -> NeoForgeCompat.swing(echo, swing.offHand());
            case TimelineAction.BlockBreak breakAction -> {
                net.minecraft.core.BlockPos pos = toMc(breakAction.pos());
                NeoForgeBlockSnapshot before = (NeoForgeBlockSnapshot) breakAction.before();
                if (breakAction.drops()) {
                    Block.dropResources(before.state(), level, pos, level.getBlockEntity(pos), echo, (ItemStack) breakAction.tool());
                }
                NeoForgeCompat.destroyBlock(level, pos, echo);
                // Freshly spawned loot
                dropped.addAll(level.getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(1.5), item -> item.tickCount == 0));
            }
            case TimelineAction.BlockChange change -> restoreBlock(change.pos(), change.after());
            case TimelineAction.ItemDrop drop -> {
                ItemEntity item = new ItemEntity(level, drop.x(), drop.y(), drop.z(),
                        ((ItemStack) drop.stack()).copy(), drop.vx(), drop.vy(), drop.vz());
                item.setPickUpDelay(40);
                level.addFreshEntity(item);
                dropped.add(item);
            }
            case TimelineAction.Hurt ignored -> hurt(level, echo);
            case TimelineAction.Death death -> {
                hurt(level, echo);
                for (Object drop : death.drops()) {
                    ItemEntity item = new ItemEntity(level, echo.getX(), echo.getY(), echo.getZ(), ((ItemStack) drop).copy());
                    level.addFreshEntity(item);
                    dropped.add(item);
                }
            }
            case TimelineAction.Chat chat -> server.getPlayerList().broadcastSystemMessage(Component.literal(
                    Texts.chatLine(timeline, chat.message())), false);
            case TimelineAction.Announcement announcement -> server.getPlayerList().broadcastSystemMessage(withFirstArgument(
                    (Component) announcement.message(),
                    Component.literal(Texts.echoName(timeline))), false);
            case TimelineAction.ItemPickup ignored -> {
            }
        }
        return dropped;
    }

    /** Player concerned, or null */
    public ServerPlayer subjectOf(Component message) {
        if (!(message.getContents() instanceof TranslatableContents translatable)
                || translatable.getKey().startsWith("multiplayer.player.") || translatable.getArgs().length == 0) {
            return null;
        }
        Object first = translatable.getArgs()[0];
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.getDisplayName().equals(first)) {
                return player;
            }
        }
        return null;
    }

    private static Component withFirstArgument(Component message, Component first) {
        if (!(message.getContents() instanceof TranslatableContents translatable) || translatable.getArgs().length == 0) {
            return message;
        }
        Object[] args = translatable.getArgs().clone();
        args[0] = first;
        MutableComponent renamed = MutableComponent.create(new TranslatableContents(translatable.getKey(), translatable.getFallback(), args))
                .setStyle(message.getStyle());
        message.getSiblings().forEach(renamed::append);
        return renamed;
    }

    private static void hurt(ServerLevel level, ServerPlayer echo) {
        level.getChunkSource().sendToTrackingPlayers(echo, new ClientboundHurtAnimationPacket(echo));
        level.playSound(null, echo.getX(), echo.getY(), echo.getZ(), SoundEvents.PLAYER_HURT, SoundSource.PLAYERS, 1f, 1f);
    }

    @Override
    public void die(ServerPlayer echo) {
        ((ServerLevel) echo.level()).broadcastEntityEvent(echo, DEATH_EVENT);
    }

    @Override
    public void vanish(ServerPlayer echo) {
        if (!echo.isRemoved()) {
            ((ServerLevel) echo.level()).broadcastEntityEvent(echo, POOF_EVENT);
        }
        despawn(echo);
    }

    @Override
    public void despawn(ServerPlayer echo) {
        echoes.remove(echo);
        for (ServerPlayer viewer : server.getPlayerList().getPlayers()) {
            viewer.connection.send(new net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket(List.of(echo.getUUID())));
        }
        echo.discard();
    }

    @Override
    public Object entityOf(ServerPlayer echo) {
        return echo;
    }

    @Override
    public List<Object> itemsInReach(ServerPlayer echo, double margin) {
        AABB reach = echo.getBoundingBox().inflate(1.0 + margin, 0.5 + margin, 1.0 + margin);
        return new ArrayList<>(echo.level().getEntitiesOfClass(ItemEntity.class, reach, item -> !item.isRemoved()));
    }

    @Override
    public boolean isGone(Object item) {
        return ((ItemEntity) item).isRemoved();
    }

    @Override
    public boolean sameItem(Object item, Object stack) {
        return ItemStack.isSameItemSameComponents(((ItemEntity) item).getItem(), (ItemStack) stack);
    }

    @Override
    public int count(Object item) {
        return ((ItemEntity) item).getItem().getCount();
    }

    @Override
    public boolean canPickUp(Object item) {
        return !((ItemEntity) item).hasPickUpDelay();
    }

    @Override
    public void take(ServerPlayer echo, Object item, int amount) {
        ItemEntity entity = (ItemEntity) item;
        if (entity.level() == echo.level()) {
            echo.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
        }
        ItemStack left = entity.getItem().copy();
        left.shrink(amount);
        if (left.isEmpty()) {
            entity.discard();
        } else {
            entity.setItem(left);
        }
    }

    @Override
    public Object snapshotBlock(BlockPos pos) {
        ServerLevel level = level(pos.world());
        net.minecraft.core.BlockPos mcPos = toMc(pos);

        List<ItemStack> contents = null;
        BlockEntity blockEntity = level.getBlockEntity(mcPos);
        if (blockEntity instanceof Container container) {
            contents = new ArrayList<>(container.getContainerSize());
            for (int i = 0; i < container.getContainerSize(); i++) {
                contents.add(container.getItem(i).copy());
            }
        } else {
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, mcPos, null);
            if (handler != null) {
                contents = new ArrayList<>(handler.getSlots());
                for (int i = 0; i < handler.getSlots(); i++) {
                    contents.add(handler.getStackInSlot(i).copy());
                }
            }
        }
        return new NeoForgeBlockSnapshot(level.getBlockState(mcPos), contents);
    }

    @Override
    public boolean sameState(BlockPos pos, Object snapshot) {
        BlockState current = level(pos.world()).getBlockState(toMc(pos));
        return current.equals(((NeoForgeBlockSnapshot) snapshot).state());
    }

    @Override
    public void restoreBlock(BlockPos pos, Object snapshot) {
        NeoForgeBlockSnapshot block = (NeoForgeBlockSnapshot) snapshot;
        ServerLevel level = level(pos.world());
        net.minecraft.core.BlockPos mcPos = toMc(pos);

        level.setBlock(mcPos, block.state(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);

        if (block.contents() != null) {
            if (level.getBlockEntity(mcPos) instanceof Container container) {
                for (int i = 0; i < Math.min(container.getContainerSize(), block.contents().size()); i++) {
                    container.setItem(i, block.contents().get(i).copy());
                }
                container.setChanged();
            } else {
                IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, mcPos, null);
                if (handler instanceof IItemHandlerModifiable modifiable) {
                    for (int i = 0; i < Math.min(modifiable.getSlots(), block.contents().size()); i++) {
                        modifiable.setStackInSlot(i, block.contents().get(i).copy());
                    }
                }
            }
        }
    }

    public static BlockPos fromMc(ServerLevel level, net.minecraft.core.BlockPos pos) {
        return new BlockPos(worldKey(level), pos.getX(), pos.getY(), pos.getZ());
    }

    private static net.minecraft.core.BlockPos toMc(BlockPos pos) {
        return new net.minecraft.core.BlockPos(pos.x(), pos.y(), pos.z());
    }

    private DynamicOps<JsonElement> ops() {
        return server.registryAccess().createSerializationContext(JsonOps.INSTANCE);
    }

    private <T> JsonElement toJson(Codec<T> codec, T value) {
        return codec.encodeStart(ops(), value).getOrThrow();
    }

    private <T> T fromJson(Codec<T> codec, JsonElement json) {
        return codec.parse(ops(), json).getOrThrow();
    }

    @Override
    public String encodeItem(Object stack) {
        return toJson(ItemStack.OPTIONAL_CODEC, (ItemStack) stack).toString();
    }

    @Override
    public Object decodeItem(String encoded) {
        return fromJson(ItemStack.OPTIONAL_CODEC, JsonParser.parseString(encoded));
    }

    @Override
    public String encodeBlock(Object snapshot) {
        NeoForgeBlockSnapshot block = (NeoForgeBlockSnapshot) snapshot;
        JsonObject json = new JsonObject();
        json.add("state", toJson(BlockState.CODEC, block.state()));
        if (block.contents() != null) {
            JsonArray contents = new JsonArray();
            for (ItemStack stack : block.contents()) {
                contents.add(toJson(ItemStack.OPTIONAL_CODEC, stack));
            }
            json.add("contents", contents);
        }
        return json.toString();
    }

    @Override
    public Object decodeBlock(BlockPos pos, String encoded) {
        JsonObject json = JsonParser.parseString(encoded).getAsJsonObject();
        BlockState state = fromJson(BlockState.CODEC, json.get("state"));
        List<ItemStack> contents = null;
        if (json.has("contents")) {
            contents = new ArrayList<>();
            for (JsonElement stack : json.getAsJsonArray("contents")) {
                contents.add(fromJson(ItemStack.OPTIONAL_CODEC, stack));
            }
        }
        return new NeoForgeBlockSnapshot(state, contents);
    }

    @Override
    public String encodeText(Object message) {
        return toJson(ComponentSerialization.CODEC, (Component) message).toString();
    }

    @Override
    public Object decodeText(String encoded) {
        return fromJson(ComponentSerialization.CODEC, JsonParser.parseString(encoded));
    }

    @Override
    public String encodeProfile(Object profile) {
        GameProfile gameProfile = (GameProfile) profile;
        return new SkinProfile(gameProfile.getId(), gameProfile.getName(), gameProfile.getProperties().values().stream()
                .map(property -> new SkinProfile.Property(property.getName(), property.getValue(), property.getSignature()))
                .toList()).toJson();
    }

    @Override
    public Object decodeProfile(String encoded) {
        SkinProfile saved = SkinProfile.fromJson(encoded);
        GameProfile profile = new GameProfile(saved.id(), saved.name());
        for (SkinProfile.Property property : saved.properties()) {
            profile.getProperties().put(property.name(), new Property(property.name(), property.value(), property.signature()));
        }
        return profile;
    }

    private static String worldKey(net.minecraft.world.level.Level level) {
        return level.dimension().toString();
    }

    private ServerLevel level(String key) {
        for (ServerLevel level : server.getAllLevels()) {
            if (worldKey(level).equals(key)) {
                return level;
            }
        }
        throw new IllegalStateException("Unknown world " + key);
    }

    private static String language(ServerPlayer player) {
        return player.clientInformation().language();
    }

    @Override
    public void announceLoop(int loop) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            player.connection.send(new ClientboundSetTitlesAnimationPacket(0, 40, 10));
            player.connection.send(new ClientboundSetTitleTextPacket(Component.literal(Messages.get(language(player), "title.loop", loop))));
            player.connection.send(new ClientboundSetSubtitleTextPacket(Component.empty()));
        }
    }

    @Override
    public void actionBar(int secondsLeft, int loop, int echoes) {
        String time = Texts.clock(secondsLeft);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            String language = language(player);
            Component bar = Component.literal(Messages.get(language, "actionbar.next") + time
                    + Messages.get(language, "actionbar.info", loop, echoes));
            player.connection.send(new ClientboundSetActionBarTextPacket(bar));
        }
    }

    @Override
    public void countdown(int secondsLeft) {
        if (secondsLeft <= 0) {
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            player.connection.send(new ClientboundSetTitlesAnimationPacket(0, 22, 0));
            player.connection.send(new ClientboundSetTitleTextPacket(Component.literal(String.valueOf(secondsLeft))));
            player.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal(Messages.get(language(player), "countdown.subtitle"))));
            player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.NOTE_BLOCK_HAT.value(), SoundSource.MASTER, 1f, 1f);
        }
    }
}

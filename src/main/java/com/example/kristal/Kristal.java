package com.example.kristal;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.item.Items;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

public class Kristal implements ClientModInitializer {
    // Tek oyunculu / entegre sunucu kuyruğu
    private record ServerPlaced(ServerWorld world, ServerPlayerEntity player, BlockPos pos) {}
    // Uzak çok oyunculu sunucu kuyruğu (istemci tarafı)
    private record ClientPlaced(ClientWorld world, BlockPos pos, int ticksLeft) {
        ClientPlaced tickDown() {
            return new ClientPlaced(world, pos, ticksLeft - 1);
        }
    }

    private final List<ServerPlaced> serverQueue = new ArrayList<>();
    private final List<ClientPlaced> clientQueue = new ArrayList<>();
    private static boolean enabled = true;

    private static final KeyBinding.Category CATEGORY =
            KeyBinding.Category.create(Identifier.of("kristal", "main"));

    private static KeyBinding TOGGLE_KEY;

    private static boolean allowServer(MinecraftServer server) {
        return server != null;
    }

    @Override
    public void onInitializeClient() {
        TOGGLE_KEY = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.kristal.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, CATEGORY));

        // 1. Blok yerleştirme (hem tek oyunculu ServerWorld hem çok oyunculu ClientWorld)
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!enabled) return ActionResult.PASS;
            if (!player.getStackInHand(hand).isOf(Items.END_CRYSTAL)) return ActionResult.PASS;

            BlockPos base = hit.getBlockPos();
            if (!world.getBlockState(base).isOf(Blocks.OBSIDIAN) && !world.getBlockState(base).isOf(Blocks.BEDROCK)) {
                return ActionResult.PASS;
            }

            BlockPos above = base.up();
            Box checkBox = new Box(above);

            // Tek oyunculu veya entegre sunucu
            if (world instanceof ServerWorld sw && player instanceof ServerPlayerEntity sp && allowServer(sw.getServer())) {
                if (sw.getEntitiesByClass(EndCrystalEntity.class, checkBox, e -> true).isEmpty()) {
                    serverQueue.add(new ServerPlaced(sw, sp, above));
                }
            }
            // Harici çok oyunculu sunucu (istemci tarafı)
            else if (world instanceof ClientWorld cw && player.getEntityWorld().isClient()) {
                if (cw.getEntitiesByClass(EndCrystalEntity.class, checkBox, e -> true).isEmpty()) {
                    // Kristalin sunucudan geri gelmesi için birkaç tick bekleme payı veriyoruz
                    clientQueue.add(new ClientPlaced(cw, above, 6));
                }
            }

            return ActionResult.PASS;
        });

        // 2. Tek oyunculu / entegre sunucu tick işleyişi
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (!enabled) {
                serverQueue.clear();
                return;
            }
            for (ServerPlaced p : serverQueue) {
                if (p.world().getServer() != server || !allowServer(server)) continue;
                for (EndCrystalEntity c : p.world().getEntitiesByClass(EndCrystalEntity.class, new Box(p.pos()), e -> true)) {
                    c.damage(p.world(), p.world().getDamageSources().playerAttack(p.player()), 1.0F);
                    if (!c.isRemoved()) c.kill(p.world());
                }
            }
            serverQueue.clear();
        });

        // 3. İstemci tick işleyişi (K tuşu + çok oyunculu sunucuda kristale saldırı paketi)
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.options == null) return;

            while (TOGGLE_KEY.wasPressed()) {
                enabled = !enabled;
                if (client.player != null) {
                    client.player.sendMessage(
                            Text.literal("Kristal: " + (enabled ? "AÇIK" : "KAPALI")),
                            true
                    );
                }
            }

            if (!enabled || client.player == null || client.interactionManager == null) {
                clientQueue.clear();
                return;
            }

            // Tek oyunculu entegre sunucu çalışıyorsa ServerTickEvents zaten halleder
            if (client.isInSingleplayer()) {
                clientQueue.clear();
                return;
            }

            Iterator<ClientPlaced> it = clientQueue.iterator();
            while (it.hasNext()) {
                ClientPlaced p = it.next();
                if (client.world != p.world()) {
                    it.remove();
                    continue;
                }

                List<EndCrystalEntity> crystals = p.world().getEntitiesByClass(
                        EndCrystalEntity.class, new Box(p.pos()).expand(0.5), e -> true
                );

                if (!crystals.isEmpty()) {
                    EndCrystalEntity target = crystals.get(0);
                    client.interactionManager.attackEntity(client.player, target);
                    client.player.swingHand(Hand.MAIN_HAND);
                    it.remove();
                } else if (p.ticksLeft() <= 0) {
                    it.remove();
                } else {
                    it.remove();
                    clientQueue.add(p.tickDown());
                }
            }
        });
    }
}
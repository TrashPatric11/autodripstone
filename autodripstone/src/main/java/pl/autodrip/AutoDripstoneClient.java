package pl.autodrip;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.TrapdoorBlock;
import net.minecraft.block.enums.BlockHalf;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.util.function.Predicate;

/**
 * AutoDripstone (wersja z klapa):
 *  1. stawia drewniana klape (dolna polowka) przy scianie nad celem,
 *  2. stawia pointed dripstone POD klapa (na jej dolnej scianie, z kucaniem),
 *  3. otwiera klape -> dripstone traci podpore i spada na cel.
 * Mod kliencki, nie dotyka renderingu, wiec dziala razem z Sodium.
 */
public class AutoDripstoneClient implements ClientModInitializer {
    // --- ustawienia ---
    static final double TARGET_RANGE = 6.0;
    static final double REACH = 4.5;
    static final int MIN_FALL = 3;      // min. wysokosc spadku (obrazenia ~ 2 x wysokosc)
    static final int MAX_FALL = 8;
    static final int STEP_WAIT = 2;     // ticki czekania po kazdej akcji (ping)
    static final int COOLDOWN = 20;
    static final int TIMEOUT = 40;

    enum Phase { IDLE, TRAPDOOR, DRIPSTONE, OPEN }

    private static KeyBinding toggleKey;
    private boolean enabled = false;
    private Phase phase = Phase.IDLE;
    private BlockPos trap;        // pozycja klapy
    private Direction wallDir;    // kierunek od klapy do sciany
    private int wait, cooldown, timeout;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.autodrip.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_C, "category.autodrip"));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (toggleKey.wasPressed()) {
                enabled = !enabled;
                phase = Phase.IDLE;
                if (mc.player != null)
                    mc.player.sendMessage(Text.literal("AutoDripstone: " + (enabled ? "ON" : "OFF")), true);
            }
            if (!enabled || mc.player == null || mc.world == null || mc.interactionManager == null) return;
            if (cooldown > 0) { cooldown--; return; }
            if (wait > 0) { wait--; return; }
            tick(mc);
        });
    }

    private void tick(MinecraftClient mc) {
        ClientPlayerEntity me = mc.player;
        ClientWorld w = mc.world;

        if (phase != Phase.IDLE) {
            if (++timeout > TIMEOUT || me.getEyePos().distanceTo(Vec3d.ofCenter(trap)) > REACH) {
                phase = Phase.IDLE;
                cooldown = COOLDOWN;
                return;
            }
        }

        switch (phase) {
            case IDLE -> findSetup(me, w);
            case TRAPDOOR -> doTrapdoor(mc, me, w);
            case DRIPSTONE -> doDripstone(mc, me, w);
            case OPEN -> doOpen(mc, me, w);
        }
    }

    // ---------- faza IDLE: cel + miejsce na klape ----------
    private void findSetup(ClientPlayerEntity me, ClientWorld w) {
        PlayerEntity target = null;
        double best = TARGET_RANGE * TARGET_RANGE;
        for (PlayerEntity p : w.getPlayers()) {
            if (p == me || p.isSpectator() || !p.isAlive()) continue;
            double d = p.squaredDistanceTo(me);
            if (d < best) { best = d; target = p; }
        }
        if (target == null) return;
        if (findSlot(me, s -> s.isOf(Items.POINTED_DRIPSTONE)) < 0) return;
        if (findSlot(me, s -> s.isIn(ItemTags.WOODEN_TRAPDOORS)) < 0) return;

        BlockPos base = target.getBlockPos();
        for (int dy = MAX_FALL; dy >= MIN_FALL + 1; dy--) {
            BlockPos t = base.up(dy);
            BlockState st = w.getBlockState(t);
            boolean okTrap = st.isAir() || (st.getBlock() instanceof TrapdoorBlock
                    && st.get(TrapdoorBlock.HALF) == BlockHalf.BOTTOM);
            if (!okTrap) continue;
            if (!w.getBlockState(t.down()).isAir()) continue;
            if (me.getEyePos().distanceTo(Vec3d.ofCenter(t)) > REACH) continue;
            if (!columnClear(w, t.down(), base.up(2))) continue;

            Direction wall = null;
            for (Direction d : Direction.Type.HORIZONTAL) {
                BlockPos n = t.offset(d);
                if (w.getBlockState(n).isSideSolidFullSquare(w, n, d.getOpposite())) { wall = d; break; }
            }
            if (wall == null && st.isAir()) continue; // do postawienia klapy potrzebna sciana
            trap = t;
            wallDir = wall;
            phase = Phase.TRAPDOOR;
            timeout = 0;
            return;
        }
    }

    private boolean columnClear(ClientWorld w, BlockPos from, BlockPos to) {
        for (int y = from.getY() - 1; y >= to.getY(); y--) {
            if (!w.getBlockState(new BlockPos(from.getX(), y, from.getZ())).isAir()) return false;
        }
        return true;
    }

    // ---------- faza 1: klapa (dolna polowka, zamknieta) ----------
    private void doTrapdoor(MinecraftClient mc, ClientPlayerEntity me, ClientWorld w) {
        BlockState st = w.getBlockState(trap);
        if (st.getBlock() instanceof TrapdoorBlock) {
            if (st.get(TrapdoorBlock.HALF) != BlockHalf.BOTTOM) { abort(); return; }
            if (st.get(TrapdoorBlock.OPEN)) { // zamknij stara klape
                click(mc, me, new BlockHitResult(Vec3d.ofCenter(trap).add(0, 0.5, 0), Direction.UP, trap, false));
                wait = STEP_WAIT;
                return;
            }
            phase = Phase.DRIPSTONE;
            return;
        }
        if (!st.isAir() || wallDir == null) { abort(); return; }

        int slot = findSlot(me, s -> s.isIn(ItemTags.WOODEN_TRAPDOORS));
        if (slot < 0) { abort(); return; }
        int prev = me.getInventory().selectedSlot;
        me.getInventory().selectedSlot = slot;

        // klik w sciane w dolnej polowce bloku => klapa w dolnej polowce
        BlockPos wall = trap.offset(wallDir);
        Direction face = wallDir.getOpposite();
        Vec3d hitPos = Vec3d.ofCenter(wall).add(face.getOffsetX() * 0.5, -0.25, face.getOffsetZ() * 0.5);
        click(mc, me, new BlockHitResult(hitPos, face, wall, false));

        me.getInventory().selectedSlot = prev;
        wait = STEP_WAIT;
    }

    // ---------- faza 2: dripstone pod klapa (z kucaniem) ----------
    private void doDripstone(MinecraftClient mc, ClientPlayerEntity me, ClientWorld w) {
        BlockState st = w.getBlockState(trap);
        if (!(st.getBlock() instanceof TrapdoorBlock) || st.get(TrapdoorBlock.OPEN)
                || st.get(TrapdoorBlock.HALF) != BlockHalf.BOTTOM) {
            phase = Phase.TRAPDOOR;
            return;
        }
        if (w.getBlockState(trap.down()).isOf(Blocks.POINTED_DRIPSTONE)) {
            phase = Phase.OPEN;
            return;
        }
        int slot = findSlot(me, s -> s.isOf(Items.POINTED_DRIPSTONE));
        if (slot < 0) { abort(); return; }
        int prev = me.getInventory().selectedSlot;
        me.getInventory().selectedSlot = slot;

        // kucamy, zeby klik nie otworzyl klapy, tylko postawil blok
        sneak(me, true);
        click(mc, me, new BlockHitResult(
                new Vec3d(trap.getX() + 0.5, trap.getY(), trap.getZ() + 0.5), Direction.DOWN, trap, false));
        sneak(me, false);

        me.getInventory().selectedSlot = prev;
        wait = STEP_WAIT;
    }

    // ---------- faza 3: otwarcie klapy => dripstone spada ----------
    private void doOpen(MinecraftClient mc, ClientPlayerEntity me, ClientWorld w) {
        if (!w.getBlockState(trap.down()).isOf(Blocks.POINTED_DRIPSTONE)) {
            // dripstone juz spadl albo go nie ma
            BlockState st = w.getBlockState(trap);
            if (st.getBlock() instanceof TrapdoorBlock && st.get(TrapdoorBlock.OPEN)) {
                phase = Phase.IDLE;
                cooldown = COOLDOWN;
            } else {
                phase = Phase.DRIPSTONE;
            }
            return;
        }
        BlockState st = w.getBlockState(trap);
        if (st.getBlock() instanceof TrapdoorBlock && !st.get(TrapdoorBlock.OPEN)) {
            click(mc, me, new BlockHitResult(Vec3d.ofCenter(trap).add(0, 0.5, 0), Direction.UP, trap, false));
            wait = STEP_WAIT;
        }
    }

    // ---------- narzedzia ----------
    private void click(MinecraftClient mc, ClientPlayerEntity me, BlockHitResult hit) {
        mc.interactionManager.interactBlock(me, Hand.MAIN_HAND, hit);
        me.swingHand(Hand.MAIN_HAND);
    }

    private void sneak(ClientPlayerEntity me, boolean on) {
        me.networkHandler.sendPacket(new ClientCommandC2SPacket(me,
                on ? ClientCommandC2SPacket.Mode.PRESS_SHIFT_KEY : ClientCommandC2SPacket.Mode.RELEASE_SHIFT_KEY));
        me.setSneaking(on);
    }

    private int findSlot(ClientPlayerEntity me, Predicate<net.minecraft.item.ItemStack> p) {
        for (int i = 0; i < 9; i++) if (p.test(me.getInventory().getStack(i))) return i;
        return -1;
    }

    private void abort() {
        phase = Phase.IDLE;
        cooldown = COOLDOWN;
    }
}

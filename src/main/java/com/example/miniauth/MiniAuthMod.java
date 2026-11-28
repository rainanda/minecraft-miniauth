package com.example.miniauth;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.TypedActionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MiniAuthMod implements DedicatedServerModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("miniauth");

    private static final int GUI_DELAY_TICKS = 30;

    /** Pemain yang belum login. Selama ada di sini, pemain "terkunci". */
    private static final Map<UUID, AuthSession> SESSIONS = new ConcurrentHashMap<>();
    /** Nama -> waktu (ms) sampai kapan nama itu dikunci karena terlalu banyak password salah. */
    private static final Map<String, Long> LOCKOUTS = new ConcurrentHashMap<>();

    private static Config config;
    private static AccountStore accounts;
    private static ExecutorService worker;

    // ---------------------------------------------------------------- init

    @Override
    public void onInitializeServer() {
        config = Config.load();
        if (!config.enabled) {
            LOGGER.warn("MiniAuth dimatikan di config (enabled=false). Server TIDAK dilindungi login.");
            return;
        }

        accounts = new AccountStore(FabricLoader.getInstance().getConfigDir().resolve("miniauth_accounts.json"),
                config.pbkdf2Iterations);
        worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "MiniAuth-Worker");
            t.setDaemon(true);
            return t;
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onJoin(handler.player));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> SESSIONS.remove(handler.player.getUuid()));
        ServerTickEvents.END_SERVER_TICK.register(this::onTick);

        // Pemain yang belum login tidak boleh melakukan apa pun
        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) -> !isLockedEntity(sender));
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> !isLockedEntity(entity));
        UseBlockCallback.EVENT.register((player, world, hand, hit) ->
                isLockedEntity(player) ? ActionResult.FAIL : ActionResult.PASS);
        UseItemCallback.EVENT.register((player, world, hand) ->
                isLockedEntity(player) ? TypedActionResult.fail(player.getStackInHand(hand))
                        : TypedActionResult.pass(player.getStackInHand(hand)));
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) ->
                isLockedEntity(player) ? ActionResult.FAIL : ActionResult.PASS);
        AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) ->
                isLockedEntity(player) ? ActionResult.FAIL : ActionResult.PASS);
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hit) ->
                isLockedEntity(player) ? ActionResult.FAIL : ActionResult.PASS);
        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> !isLockedEntity(player));

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(CommandManager.literal("miniauth")
                        .requires(source -> source.hasPermissionLevel(3))
                        .then(CommandManager.literal("reset")
                                .then(CommandManager.argument("name", StringArgumentType.word())
                                        .executes(ctx -> {
                                            String name = StringArgumentType.getString(ctx, "name");
                                            boolean removed = accounts.remove(name.toLowerCase(Locale.ROOT));
                                            ctx.getSource().sendFeedback(() -> Text.literal(removed
                                                    ? "Akun " + name + " dihapus. Pemain itu bisa daftar ulang saat masuk."
                                                    : "Tidak ada akun bernama " + name + "."), true);
                                            return removed ? 1 : 0;
                                        })))
                        .then(CommandManager.literal("forcelogin")
                                .then(CommandManager.argument("player", EntityArgumentType.player())
                                        .executes(ctx -> {
                                            ServerPlayerEntity target = EntityArgumentType.getPlayer(ctx, "player");
                                            AuthSession s = SESSIONS.get(target.getUuid());
                                            if (s == null) {
                                                ctx.getSource().sendFeedback(() -> Text.literal("Pemain itu sudah login."), false);
                                                return 0;
                                            }
                                            unlock(target, s);
                                            ctx.getSource().sendFeedback(() -> Text.literal("Login paksa berhasil."), true);
                                            return 1;
                                        })))));

        LOGGER.info("MiniAuth aktif. {} akun terdaftar.", accounts.count());
    }

    // ---------------------------------------------------------------- status kunci

    /** Dipakai oleh mixin command. */
    public static boolean isLocked(ServerPlayerEntity player) {
        return SESSIONS.containsKey(player.getUuid());
    }

    private static boolean isLockedEntity(Entity entity) {
        return entity instanceof ServerPlayerEntity player && SESSIONS.containsKey(player.getUuid());
    }

    // ---------------------------------------------------------------- join & tick

    private static void onJoin(ServerPlayerEntity player) {
        String key = player.getName().getString().toLowerCase(Locale.ROOT);

        Long until = LOCKOUTS.get(key);
        if (until != null) {
            long remaining = until - System.currentTimeMillis();
            if (remaining > 0) {
                kick(player, "Nama ini dikunci sementara karena terlalu banyak password salah. Coba lagi dalam "
                        + (remaining / 60000 + 1) + " menit.");
                return;
            }
            LOCKOUTS.remove(key);
        }

        AuthSession.Phase phase = accounts.has(key) ? AuthSession.Phase.LOGIN : AuthSession.Phase.REGISTER_FIRST;
        SESSIONS.put(player.getUuid(), new AuthSession(player, key, phase));
        applyBlindness(player);
    }

    private void onTick(MinecraftServer server) {
        if (SESSIONS.isEmpty()) {
            return;
        }
        for (AuthSession s : SESSIONS.values()) {
            ServerPlayerEntity player = server.getPlayerManager().getPlayer(s.uuid);
            if (player == null) {
                SESSIONS.remove(s.uuid);
                continue;
            }
            try {
                tickSession(player, s);
            } catch (Throwable t) {
                // Gagal = tetap terkunci dan di-kick, tidak pernah dibiarkan masuk
                LOGGER.error("Error saat memproses login {}", s.nameKey, t);
                kick(player, "Terjadi kesalahan pada sistem login.");
            }
        }
    }

    private void tickSession(ServerPlayerEntity player, AuthSession s) {
        s.ticks++;

        if (s.ticks > config.loginTimeoutSeconds * 20) {
            kick(player, "Waktu login habis.");
            return;
        }

        // Bekukan posisi
        if (player.hasVehicle()) {
            player.stopRiding();
        }
        if (s.ticks > 1 && player.squaredDistanceTo(s.x, s.y, s.z) > 0.0625) {
            player.networkHandler.requestTeleport(s.x, s.y, s.z, s.yaw, s.pitch);
        }

        if (s.ticks % 40 == 1) {
            applyBlindness(player);
        }

        // Buka (atau buka kembali) GUI kalau tidak ada layar yang terbuka
        if (s.ticks >= GUI_DELAY_TICKS && !s.busy && player.currentScreenHandler == player.playerScreenHandler) {
            LoginGui gui = new LoginGui(player, s, config.minPasswordLength);
            s.gui = gui;
            gui.open();
        }
    }

    private static void applyBlindness(ServerPlayerEntity player) {
        player.addStatusEffect(new StatusEffectInstance(StatusEffects.BLINDNESS, 100, 0, false, false, false));
    }

    // ---------------------------------------------------------------- submit

    /** Dipanggil dari tombol Konfirmasi di GUI (thread server). */
    public static void submit(ServerPlayerEntity player, AuthSession s, String rawInput) {
        if (s.busy || !SESSIONS.containsKey(s.uuid)) {
            return;
        }
        String password = rawInput == null ? "" : rawInput.trim();
        if (password.isEmpty()) {
            return;
        }
        MinecraftServer server = player.getServer();
        if (server == null) {
            return;
        }

        switch (s.phase) {
            case LOGIN -> {
                s.busy = true;
                worker.execute(() -> {
                    boolean ok;
                    try {
                        ok = accounts.verify(s.nameKey, password);
                    } catch (Throwable t) {
                        LOGGER.error("Gagal memverifikasi password", t);
                        ok = false;
                    }
                    boolean result = ok;
                    server.execute(() -> onLoginResult(server, s.uuid, result));
                });
            }
            case REGISTER_FIRST -> {
                if (password.length() < config.minPasswordLength) {
                    tell(player, "Password minimal " + config.minPasswordLength + " karakter.", Formatting.RED);
                } else {
                    s.firstPassword = password;
                    s.phase = AuthSession.Phase.REGISTER_CONFIRM;
                }
                closeGui(s);
            }
            case REGISTER_CONFIRM -> {
                if (!password.equals(s.firstPassword)) {
                    tell(player, "Password tidak sama. Ulangi dari awal.", Formatting.RED);
                    s.firstPassword = null;
                    s.phase = AuthSession.Phase.REGISTER_FIRST;
                    closeGui(s);
                    return;
                }
                s.busy = true;
                worker.execute(() -> {
                    boolean created;
                    try {
                        created = accounts.register(s.nameKey, password);
                    } catch (Throwable t) {
                        LOGGER.error("Gagal mendaftarkan akun", t);
                        created = false;
                    }
                    boolean result = created;
                    server.execute(() -> onRegisterResult(server, s.uuid, result));
                });
            }
        }
    }

    private static void onLoginResult(MinecraftServer server, UUID uuid, boolean ok) {
        AuthSession s = SESSIONS.get(uuid);
        ServerPlayerEntity player = server.getPlayerManager().getPlayer(uuid);
        if (s == null || player == null) {
            return;
        }
        s.busy = false;

        if (ok) {
            unlock(player, s);
            return;
        }

        s.attempts++;
        if (s.attempts >= config.maxAttempts) {
            LOCKOUTS.put(s.nameKey, System.currentTimeMillis() + config.lockoutMinutes * 60_000L);
            LOGGER.warn("Nama {} dikunci {} menit setelah {} password salah.", s.nameKey, config.lockoutMinutes, s.attempts);
            kick(player, "Terlalu banyak password salah.");
            return;
        }
        tell(player, "Password salah (" + s.attempts + "/" + config.maxAttempts + ").", Formatting.RED);
        closeGui(s);
    }

    private static void onRegisterResult(MinecraftServer server, UUID uuid, boolean created) {
        AuthSession s = SESSIONS.get(uuid);
        ServerPlayerEntity player = server.getPlayerManager().getPlayer(uuid);
        if (s == null || player == null) {
            return;
        }
        s.busy = false;
        s.firstPassword = null;

        if (created) {
            tell(player, "Akun berhasil dibuat.", Formatting.GREEN);
            unlock(player, s);
        } else {
            // Nama sudah didaftarkan orang lain pada saat yang sama
            s.phase = AuthSession.Phase.LOGIN;
            tell(player, "Nama ini sudah terdaftar. Silakan login.", Formatting.RED);
            closeGui(s);
        }
    }

    // ---------------------------------------------------------------- util

    private static void unlock(ServerPlayerEntity player, AuthSession s) {
        SESSIONS.remove(player.getUuid());
        closeGui(s);
        player.removeStatusEffect(StatusEffects.BLINDNESS);
        tell(player, "Login berhasil. Selamat bermain!", Formatting.GREEN);
    }

    private static void closeGui(AuthSession s) {
        LoginGui gui = s.gui;
        s.gui = null;
        if (gui != null) {
            gui.close();
        }
    }

    private static void tell(ServerPlayerEntity player, String message, Formatting color) {
        player.sendMessage(Text.literal(message).formatted(color), false);
    }

    private static void kick(ServerPlayerEntity player, String reason) {
        player.networkHandler.disconnect(Text.literal(reason));
    }
}

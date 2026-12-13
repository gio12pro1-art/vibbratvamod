package ru.otherworld.link;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Mod(OtherworldLink.ID)
public class OtherworldLink {
    public static final String ID = "otherworldlink";
    private static final Logger LOG = LogUtils.getLogger();
    private static final long LINK_COOLDOWN_MS = 30_000;

    private static final ForgeConfigSpec SPEC;
    private static final ForgeConfigSpec.ConfigValue<String> SITE_URL;
    private static final ForgeConfigSpec.ConfigValue<String> SERVER_KEY;
    private static final ForgeConfigSpec.IntValue SYNC_MINUTES;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        SITE_URL = b.comment("Адрес сайта, например https://example.ru").define("siteUrl", "");
        SERVER_KEY = b.comment("Тот же server_key, что в api/config.php").define("serverKey", "");
        SYNC_MINUTES = b.comment("Как часто отправлять статистику, минуты").defineInRange("syncMinutes", 5, 1, 60);
        SPEC = b.build();
    }

    private final Map<UUID, Long> lastLink = new HashMap<>();
    private ExecutorService executor;
    private int ticks;

    public OtherworldLink() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, SPEC);
        MinecraftForge.EVENT_BUS.register(this);
    }

    private static boolean configured() {
        return !SITE_URL.get().isBlank() && !SERVER_KEY.get().isBlank();
    }

    private static ApiClient client() {
        return new ApiClient(SITE_URL.get().trim(), SERVER_KEY.get().trim());
    }

    private ExecutorService executor() {
        if (executor == null || executor.isShutdown()) {
            executor = Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "OtherworldLink-HTTP");
                thread.setDaemon(true);
                return thread;
            });
        }
        return executor;
    }

    @SubscribeEvent
    public void onStarted(ServerStartedEvent event) {
        if (!configured()) {
            LOG.warn("OtherworldLink: set siteUrl and serverKey in config/otherworldlink-common.toml");
        }
        if (!event.getServer().usesAuthentication()) {
            LOG.warn("OtherworldLink: online-mode=false. Anyone can join with another nickname "
                    + "and open that player's website account.");
        }
    }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("link").executes(context -> {
            link(context.getSource().getPlayerOrException());
            return 1;
        }));
        // Команды администратора: в консоли панели пишутся без слэша
        event.getDispatcher().register(Commands.literal("owlink")
                .requires(source -> source.hasPermission(3))
                .then(Commands.literal("status").executes(context -> {
                    status(context.getSource());
                    return 1;
                }))
                .then(Commands.literal("sync").executes(context -> {
                    CommandSourceStack source = context.getSource();
                    if (!configured()) {
                        source.sendFailure(Component.literal("Not configured: set siteUrl and serverKey"));
                        return 0;
                    }
                    int online = source.getServer().getPlayerList().getPlayers().size();
                    sendAll(source.getServer());
                    source.sendSuccess(() -> Component.literal("Sending stats of " + online + " player(s)"), false);
                    return 1;
                })));
    }

    /** Проверка настроек и связи с сайтом: пустая синхронизация ничего не меняет. */
    private void status(CommandSourceStack source) {
        MinecraftServer server = source.getServer();
        source.sendSuccess(() -> Component.literal("online-mode: " + server.usesAuthentication()), false);
        if (!configured()) {
            source.sendFailure(Component.literal("Not configured: set siteUrl and serverKey in config/otherworldlink-common.toml"));
            return;
        }
        ApiClient api = client();
        JsonObject body = new JsonObject();
        body.add("players", new JsonArray());
        source.sendSuccess(() -> Component.literal("Checking " + SITE_URL.get() + " ..."), false);
        executor().execute(() -> {
            String error = null;
            try {
                api.post("/api/mc/sync.php", body);
            } catch (IOException | RuntimeException e) {
                error = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            String result = error;
            server.execute(() -> {
                if (result == null) {
                    source.sendSuccess(() -> Component.literal("Site connection: OK"), false);
                } else {
                    source.sendFailure(Component.literal("Site connection FAILED. " + result));
                }
            });
        });
    }

    private void link(ServerPlayer player) {
        if (!configured()) {
            player.sendSystemMessage(red("Привязка ещё не настроена. Сообщите администратору."));
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastLink.getOrDefault(player.getUUID(), 0L) < LINK_COOLDOWN_MS) {
            player.sendSystemMessage(red("Подождите 30 секунд перед новым кодом."));
            return;
        }
        lastLink.put(player.getUUID(), now);

        JsonObject body = identity(player);
        MinecraftServer server = player.server;
        UUID uuid = player.getUUID();
        ApiClient api = client();
        player.sendSystemMessage(Component.literal("Получаем код…").withStyle(ChatFormatting.GRAY));

        executor().execute(() -> {
            Component reply;
            try {
                String code = api.post("/api/mc/code.php", body).get("code").getAsString();
                reply = codeMessage(code);
            } catch (IOException | RuntimeException e) {
                LOG.warn("OtherworldLink: could not get a code: {}", e.getMessage());
                reply = red("Сайт недоступен. Попробуйте позже.");
            }
            Component message = reply;
            server.execute(() -> {
                ServerPlayer online = server.getPlayerList().getPlayer(uuid);
                if (online != null) online.sendSystemMessage(message);
            });
        });
    }

    private static Component codeMessage(String code) {
        Component clickable = Component.literal(code).withStyle(style -> style
                .withColor(ChatFormatting.GREEN)
                .withBold(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, code))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Нажми, чтобы скопировать"))));
        return Component.literal("Твой код: ").append(clickable)
                .append(Component.literal("\nВставь его на сайте в течение 10 минут. Никому не показывай!")
                        .withStyle(ChatFormatting.GRAY));
    }

    private static Component red(String text) {
        return Component.literal(text).withStyle(ChatFormatting.RED);
    }

    private static JsonObject identity(ServerPlayer player) {
        JsonObject json = new JsonObject();
        json.addProperty("uuid", player.getUUID().toString());
        json.addProperty("name", player.getGameProfile().getName());
        return json;
    }

    private static int stat(ServerPlayer player, net.minecraft.resources.ResourceLocation id) {
        return player.getStats().getValue(Stats.CUSTOM.get(id));
    }

    /** Снимок статистики. Только из игрового потока. */
    private static JsonObject snapshot(ServerPlayer player) {
        JsonObject json = identity(player);
        json.addProperty("playTicks", stat(player, Stats.PLAY_TIME));
        json.addProperty("mobKills", stat(player, Stats.MOB_KILLS));
        json.addProperty("playerKills", stat(player, Stats.PLAYER_KILLS));
        json.addProperty("deaths", stat(player, Stats.DEATHS));
        json.addProperty("firstJoin", JoinDates.get(player.server).firstJoin(player.getUUID()));
        return json;
    }

    private void send(List<JsonObject> snapshots) {
        if (!configured() || snapshots.isEmpty()) return;
        ApiClient api = client();
        // сайт принимает не больше 200 игроков за раз
        for (int from = 0; from < snapshots.size(); from += 200) {
            JsonArray array = new JsonArray();
            snapshots.subList(from, Math.min(from + 200, snapshots.size())).forEach(array::add);
            JsonObject body = new JsonObject();
            body.add("players", array);
            executor().execute(() -> {
                try {
                    api.post("/api/mc/sync.php", body);
                } catch (IOException | RuntimeException e) {
                    LOG.warn("OtherworldLink: stats were not sent: {}", e.getMessage());
                }
            });
        }
    }

    private void sendAll(MinecraftServer server) {
        List<JsonObject> snapshots = new ArrayList<>();
        server.getPlayerList().getPlayers().forEach(p -> snapshots.add(snapshot(p)));
        send(snapshots);
    }

    @SubscribeEvent
    public void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) send(List.of(snapshot(player)));
    }

    @SubscribeEvent
    public void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) send(List.of(snapshot(player)));
    }

    @SubscribeEvent
    public void onTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (++ticks < SYNC_MINUTES.get() * 60 * 20) return;
        ticks = 0;
        sendAll(event.getServer());
    }

    @SubscribeEvent
    public void onStopping(ServerStoppingEvent event) {
        sendAll(event.getServer());
        if (executor == null) return;
        // даём очереди отправиться, но не держим остановку сервера дольше 8 секунд
        executor.shutdown();
        try {
            executor.awaitTermination(8, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

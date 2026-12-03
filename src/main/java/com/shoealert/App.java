package com.shoealert;

import com.shoealert.api.ShoppingPluginClient;
import com.shoealert.model.DealAlert;
import com.shoealert.model.ShoeItem;
import com.shoealert.notify.TelegramController;
import com.shoealert.rules.DealEvaluator;
import com.shoealert.storage.PriceStateStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class App {

    public static void main(String[] args) throws Exception {
        Path baseDir = Path.of("/data/home/shoe-price-alerter");
        Path cfgPath = baseDir.resolve("config.json");
        if (!Files.exists(cfgPath)) {
            throw new IllegalStateException("Missing config.json at " + cfgPath);
        }
        String cfg = Files.readString(cfgPath, StandardCharsets.UTF_8);

        String scrapeDoToken = requireStr(cfg, "scrapeDoToken");
        String telegramToken = requireStr(cfg, "telegramBotToken");
        String telegramChatId = requireStr(cfg, "telegramChatId");
        String query = optStr(cfg, "query", "shoes");
        String googleDomain = optStr(cfg, "googleDomain", "google.co.in");
        String hl = optStr(cfg, "hl", "en");
        String gl = optStr(cfg, "gl", "in");
        String location = optStr(cfg, "location", "");
        boolean onSale = optBool(cfg, "onSale", false);
        int maxPrice = optInt(cfg, "maxPrice", 0);
        int pollMinutes = Math.max(1, optInt(cfg, "pollIntervalMinutes", 15));
        boolean enabledDefault = optBool(cfg, "enabledByDefault", true);
        int maxSimilar = optInt(cfg, "maxSimilarDeals", 3);

        List<String> targetBrands = optStringList(cfg, "targetBrands",
                List.of("nike", "adidas", "asics", "puma", "new balance"));

        AtomicReference<Double> minDropPct = new AtomicReference<>(optDouble(cfg, "minDropPercent", 20.0));
        double maxDealPrice = optDouble(cfg, "maxDealPrice", 0.0);

        AtomicBoolean active = new AtomicBoolean(enabledDefault);
        AtomicInteger apiCallsUsed = new AtomicInteger(0);
        AtomicReference<String> lastRunAt = new AtomicReference<>("never");

        ShoppingPluginClient client = new ShoppingPluginClient(
                scrapeDoToken, googleDomain, hl, gl, location, onSale, maxPrice
        );
        PriceStateStore store = new PriceStateStore(baseDir.resolve("data/state.json"));

        final TelegramController[] tgHolder = new TelegramController[1];

        Runnable runScan = () -> {
            try {
                lastRunAt.set(Instant.now().toString());
                apiCallsUsed.incrementAndGet();
                List<ShoeItem> items = client.searchShoes(query);
                DealEvaluator evaluator = new DealEvaluator(
                        targetBrands, minDropPct.get(), maxDealPrice, maxSimilar
                );

                for (ShoeItem item : items) {
                    PriceStateStore.PriceEntry prev = store.get(item.id());
                    Double prevPrice = prev != null ? prev.lastPrice() : null;
                    Double lastAlerted = (prev != null && prev.lastAlertedPrice() < Double.MAX_VALUE)
                            ? prev.lastAlertedPrice() : null;

                    Optional<DealAlert> alertOpt = evaluator.evaluate(item, prevPrice, lastAlerted, items);
                    boolean alerted = false;
                    if (alertOpt.isPresent()) {
                        DealAlert alert = alertOpt.get();
                        String directUrl = client.resolveDirectStoreUrl(
                                item.catalogId(),
                                item.immersiveToken(),
                                item.id(),
                                query,
                                item.source()
                        );
                        if (directUrl != null && !directUrl.isBlank()) {
                            ShoeItem updatedItem = new ShoeItem(
                                    item.id(), item.title(), item.source(), item.price(), item.oldPrice(),
                                    directUrl, item.tag(), item.rating(), item.reviews(), item.catalogId(), item.immersiveToken()
                            );
                            alert = new DealAlert(updatedItem, alert.matchedBrand(), alert.dropPercent(), alert.reason(), alert.similarDeals());
                        }
                        tgHolder[0].sendDealAlert(alert);
                        alerted = true;
                    }
                    store.recordObservation(item.id(), item.price(), alerted);
                }
                System.out.println("[" + Instant.now() + "] Scan complete. Items fetched: " + items.size());
            } catch (Exception e) {
                System.err.println("[" + Instant.now() + "] Scan failed: " + e.getMessage());
            }
        };

        TelegramController tg = new TelegramController(
                telegramToken,
                telegramChatId,
                () -> active.set(true),
                () -> active.set(false),
                runScan,
                minDropPct::set,
                () -> String.format(
                        "Status: %s | Interval: %d min | Min Drop: %.1f%% | Query: %s | Session API calls: %d | Last run: %s",
                        active.get() ? "ON" : "OFF",
                        pollMinutes,
                        minDropPct.get(),
                        query,
                        apiCallsUsed.get(),
                        lastRunAt.get()
                )
        );
        tgHolder[0] = tg;

        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);

        // Listen for Telegram commands every 5 seconds
        scheduler.scheduleAtFixedRate(tg::pollCommandsOnce, 0, 5, TimeUnit.SECONDS);

        // Poll Google Shopping API every N minutes when active
        scheduler.scheduleAtFixedRate(() -> {
            if (active.get()) {
                runScan.run();
            }
        }, 0, pollMinutes, TimeUnit.MINUTES);

        tg.sendMessage("Shoe Price Alerter started.\n" + (active.get() ? "Auto-scan is ON (every " + pollMinutes + " min)." : "Auto-scan is OFF."));
    }

    private static String requireStr(String json, String key) {
        String val = optStr(json, key, "");
        if (val.isBlank() || val.startsWith("YOUR_")) {
            throw new IllegalArgumentException("Set '" + key + "' in config.json");
        }
        return val;
    }

    private static String optStr(String json, String key, String def) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").matcher(json);
        return m.find() ? m.group(1) : def;
    }

    private static boolean optBool(String json, String key, boolean def) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(true|false)").matcher(json);
        return m.find() ? Boolean.parseBoolean(m.group(1)) : def;
    }

    private static int optInt(String json, String key, int def) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?\\d+)").matcher(json);
        return m.find() ? Integer.parseInt(m.group(1)) : def;
    }

    private static double optDouble(String json, String key, double def) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").matcher(json);
        return m.find() ? Double.parseDouble(m.group(1)) : def;
    }

    private static List<String> optStringList(String json, String key, List<String> def) {
        Matcher arrMatcher = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\\[(.*?)\\]", Pattern.DOTALL).matcher(json);
        if (!arrMatcher.find()) return def;
        List<String> out = new ArrayList<>();
        Matcher itemMatcher = Pattern.compile("\"((?:\\\\.|[^\"\\\\])*)\"").matcher(arrMatcher.group(1));
        while (itemMatcher.find()) {
            out.add(itemMatcher.group(1));
        }
        return out.isEmpty() ? def : out;
    }
}
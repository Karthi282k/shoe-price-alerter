package com.shoealert.notify;

import com.shoealert.model.DealAlert;
import com.shoealert.model.ShoeItem;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.Runnable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TelegramController {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private final String botToken;
    private final String chatId;
    private final Runnable onStartPolling;
    private final Runnable onStopPolling;
    private final Runnable onManualCheck;
    private final Consumer<Double> onChangeDropThreshold;
    private final java.util.function.Supplier<String> statusSupplier;

    private volatile long lastUpdateId = 0;

    public TelegramController(
            String botToken,
            String chatId,
            Runnable onStartPolling,
            Runnable onStopPolling,
            Runnable onManualCheck,
            Consumer<Double> onChangeDropThreshold,
            java.util.function.Supplier<String> statusSupplier
    ) {
        this.botToken = botToken;
        this.chatId = chatId;
        this.onStartPolling = onStartPolling;
        this.onStopPolling = onStopPolling;
        this.onManualCheck = onManualCheck;
        this.onChangeDropThreshold = onChangeDropThreshold;
        this.statusSupplier = statusSupplier;
    }

    public void sendMessage(String text) {
        try {
            String url = "https://api.telegram.org/bot" + botToken
                    + "/sendMessage?chat_id=" + enc(chatId)
                    + "&disable_web_page_preview=true"
                    + "&text=" + enc(text);
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .GET()
                    .build();
            HTTP.send(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) {
            System.err.println("Telegram send error: " + e.getMessage());
        }
    }

    public void sendDealAlert(DealAlert alert) {
        ShoeItem item = alert.item();
        StringBuilder sb = new StringBuilder();
        sb.append("SHOE DEAL ALERT (").append(alert.reason()).append(")\n");
        sb.append("Brand: ").append(alert.matchedBrand().toUpperCase()).append("\n");
        sb.append("Model: ").append(item.title()).append("\n");
        sb.append("Store: ").append(item.source()).append("\n");
        sb.append("Price: ").append(item.price());
        if (item.oldPrice() != null && item.oldPrice() > item.price()) {
            sb.append(" (was ").append(item.oldPrice()).append(")");
        }
        sb.append("\n");
        if (item.link() != null && !item.link().isBlank()) {
            sb.append("Link: ").append(item.link()).append("\n");
        }
        if (!alert.similarDeals().isEmpty()) {
            sb.append("\nSimilar Deals:\n");
            for (ShoeItem sim : alert.similarDeals()) {
                sb.append("- ").append(sim.title())
                  .append(" | ").append(sim.price())
                  .append(" (").append(sim.source()).append(")\n");
            }
        }
        sendMessage(sb.toString().trim());
    }

    public void pollCommandsOnce() {
        try {
            long offset = lastUpdateId + 1;
            String url = "https://api.telegram.org/bot" + botToken
                    + "/getUpdates?timeout=5&offset=" + offset;
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(20))
                    .GET()
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) return;

            Matcher updateMatcher = Pattern.compile("\"update_id\"\\s*:\\s*(\\d+)").matcher(resp.body());
            while (updateMatcher.find()) {
                long uid = Long.parseLong(updateMatcher.group(1));
                if (uid > lastUpdateId) lastUpdateId = uid;
            }

            Matcher msgMatcher = Pattern.compile("\"chat\"\\s*:\\s*\\{\\s*\"id\"\\s*:\\s*(-?\\d+).*?\"text\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").matcher(resp.body());
            while (msgMatcher.find()) {
                String msgChatId = msgMatcher.group(1);
                if (!msgChatId.equals(chatId)) continue;
                String cmd = msgMatcher.group(2).replace("\\/", "/").trim();
                handleCommand(cmd);
            }
        } catch (Exception ignored) {
            // Keep polling loop resilient
        }
    }

    private void handleCommand(String cmd) {
        String lower = cmd.toLowerCase();
        if (lower.equals("/on")) {
            onStartPolling.run();
            sendMessage("Scheduler ON.\n" + statusSupplier.get());
        } else if (lower.equals("/off")) {
            onStopPolling.run();
            sendMessage("Scheduler OFF (0 API credits will be spent).\n" + statusSupplier.get());
        } else if (lower.equals("/status") || lower.equals("/start")) {
            sendMessage(statusSupplier.get() + "\nCommands: /on, /off, /check, /drop <pct>, /status");
        } else if (lower.equals("/check")) {
            sendMessage("Running one immediate check...");
            onManualCheck.run();
        } else if (lower.startsWith("/drop ")) {
            try {
                double pct = Double.parseDouble(lower.substring(6).trim());
                if (pct > 0 && pct < 100) {
                    onChangeDropThreshold.accept(pct);
                    sendMessage("Updated min drop threshold to " + pct + "%");
                }
            } catch (NumberFormatException ignored) {
                sendMessage("Usage: /drop 20");
            }
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
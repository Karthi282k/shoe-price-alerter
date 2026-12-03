package com.shoealert.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class PriceStateStore {

    public record PriceEntry(double lastPrice, double lastAlertedPrice) {}

    private final Path stateFile;
    private final Map<String, PriceEntry> entries = new ConcurrentHashMap<>();

    public PriceStateStore(Path stateFile) {
        this.stateFile = stateFile;
        load();
    }

    public PriceEntry get(String id) {
        return entries.get(id);
    }

    public void recordObservation(String id, double currentPrice, boolean alerted) {
        PriceEntry prev = entries.get(id);
        double alertedPrice = alerted
                ? currentPrice
                : (prev != null ? prev.lastAlertedPrice() : Double.MAX_VALUE);
        entries.put(id, new PriceEntry(currentPrice, alertedPrice));
        save();
    }

    private void load() {
        if (!Files.exists(stateFile)) return;
        try {
            String content = Files.readString(stateFile, StandardCharsets.UTF_8);
            Pattern p = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\\{\\s*\"lastPrice\"\\s*:\\s*([0-9.]+)\\s*,\\s*\"lastAlertedPrice\"\\s*:\\s*([0-9.E+-]+)\\s*\\}");
            Matcher m = p.matcher(content);
            while (m.find()) {
                String id = unescape(m.group(1));
                double lp = Double.parseDouble(m.group(2));
                double lap = Double.parseDouble(m.group(3));
                entries.put(id, new PriceEntry(lp, lap));
            }
        } catch (Exception e) {
            System.err.println("Could not load state file: " + e.getMessage());
        }
    }

    private synchronized void save() {
        try {
            if (stateFile.getParent() != null) {
                Files.createDirectories(stateFile.getParent());
            }
            StringBuilder sb = new StringBuilder("{\n");
            int i = 0;
            for (var e : entries.entrySet()) {
                if (i++ > 0) sb.append(",\n");
                sb.append("  \"").append(escape(e.getKey())).append("\": {\"lastPrice\": ")
                  .append(e.getValue().lastPrice())
                  .append(", \"lastAlertedPrice\": ")
                  .append(e.getValue().lastAlertedPrice())
                  .append("}");
            }
            sb.append("\n}\n");
            Files.writeString(stateFile, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("Could not save state file: " + e.getMessage());
        }
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String unescape(String s) {
        return s.replace("\\\"", "\"").replace("\\\\", "\\");
    }
}
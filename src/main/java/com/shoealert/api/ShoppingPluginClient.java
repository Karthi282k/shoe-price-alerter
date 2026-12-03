package com.shoealert.api;

import com.shoealert.model.ShoeItem;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ShoppingPluginClient {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private final String token;
    private final String googleDomain;
    private final String hl;
    private final String gl;
    private final String location;
    private final boolean onSale;
    private final int maxPrice;

    public ShoppingPluginClient(
            String token,
            String googleDomain,
            String hl,
            String gl,
            String location,
            boolean onSale,
            int maxPrice
    ) {
        this.token = token;
        this.googleDomain = googleDomain;
        this.hl = hl;
        this.gl = gl;
        this.location = location;
        this.onSale = onSale;
        this.maxPrice = maxPrice;
    }

    public List<ShoeItem> searchShoes(String query) throws Exception {
        StringBuilder url = new StringBuilder("https://api.scrape.do/plugin/google/shopping")
                .append("?token=").append(enc(token))
                .append("&q=").append(enc(query))
                .append("&device=desktop")
                .append("&google_domain=").append(enc(googleDomain))
                .append("&hl=").append(enc(hl))
                .append("&gl=").append(enc(gl));

        if (location != null && !location.isBlank()) {
            url.append("&location=").append(enc(location));
        }
        if (onSale) {
            url.append("&on_sale=true");
        }
        if (maxPrice > 0) {
            url.append("&max_price=").append(maxPrice);
        }

        HttpRequest request = HttpRequest.newBuilder(URI.create(url.toString()))
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();

        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new RuntimeException("Scrape.do HTTP " + response.statusCode() + ": " + trim(response.body(), 300));
        }

        String shoppingArrayJson = extractArrayBlock(response.body(), "\"shopping_results\"");
        if (shoppingArrayJson == null || shoppingArrayJson.isBlank()) {
            return List.of();
        }

        List<String> objectBlocks = splitTopLevelObjects(shoppingArrayJson);
        List<ShoeItem> items = new ArrayList<>();
        int idx = 0;

        for (String obj : objectBlocks) {
            idx++;
            String title = unescapeJson(extractStringField(obj, "title"));
            if (title == null || title.isBlank()) continue;

            String source = unescapeJson(extractStringField(obj, "source"));
            if (source == null || source.isBlank()) source = "Store";

            Double price = extractNumberField(obj, "extracted_price");
            if (price == null || price <= 0) {
                price = parsePriceFallback(extractStringField(obj, "price"));
            }
            if (price == null || price <= 0) continue;

            Double oldPrice = extractNumberField(obj, "extracted_old_price");
            if (oldPrice == null) {
                oldPrice = parsePriceFallback(extractStringField(obj, "old_price"));
            }

            String productId = extractStringField(obj, "product_id");
            if (productId == null || productId.isBlank()) {
                productId = extractStringField(obj, "catalog_id");
            }
            if (productId == null || productId.isBlank()) {
                productId = Integer.toHexString((title + "|" + source + "|" + idx).hashCode());
            }

            String link = unescapeJson(extractStringField(obj, "product_link"));
            if (link == null) link = "";

            String tag = unescapeJson(extractStringField(obj, "tag"));
            Double rating = extractNumberField(obj, "rating");
            Double reviewsNum = extractNumberField(obj, "reviews");
            Integer reviews = reviewsNum != null ? reviewsNum.intValue() : null;

           String catalogId = extractStringField(obj, "catalog_id");
            String immersiveToken = extractStringField(obj, "immersive_product_page_token");

            items.add(new ShoeItem(
                    productId, title, source, price, oldPrice, link, tag, rating, reviews, catalogId, immersiveToken
            ));
        }

        return items;
    }

    private static String enc(String val) {
        return URLEncoder.encode(val, StandardCharsets.UTF_8);
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private static String extractArrayBlock(String json, String key) {
        int keyIdx = json.indexOf(key);
        if (keyIdx < 0) return null;
        int bracketStart = json.indexOf('[', keyIdx + key.length());
        if (bracketStart < 0) return null;
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = bracketStart; i < json.length(); i++) {
            char c = json.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\' && inString) {
                escaped = true;
                continue;
            }
            if (c == '"') {
                inString = !inString;
                continue;
            }
            if (!inString) {
                if (c == '[') depth++;
                else if (c == ']') {
                    depth--;
                    if (depth == 0) {
                        return json.substring(bracketStart, i + 1);
                    }
                }
            }
        }
        return null;
    }

    private static List<String> splitTopLevelObjects(String arrayJson) {
        List<String> objs = new ArrayList<>();
        int depth = 0;
        int start = -1;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < arrayJson.length(); i++) {
            char c = arrayJson.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\' && inString) {
                escaped = true;
                continue;
            }
            if (c == '"') {
                inString = !inString;
                continue;
            }
            if (!inString) {
                if (c == '{') {
                    if (depth == 0) start = i;
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0 && start >= 0) {
                        objs.add(arrayJson.substring(start, i + 1));
                        start = -1;
                    }
                }
            }
        }
        return objs;
    }

    private static String extractStringField(String obj, String field) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(field) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
        Matcher m = p.matcher(obj);
        return m.find() ? m.group(1) : null;
    }

    private static Double extractNumberField(String obj, String field) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(field) + "\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)");
        Matcher m = p.matcher(obj);
        if (!m.find()) return null;
        try {
            return Double.parseDouble(m.group(1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Double parsePriceFallback(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.replaceAll("[^0-9.]", "");
        if (cleaned.isBlank()) return null;
        try {
            return Double.parseDouble(cleaned);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String unescapeJson(String s) {
        if (s == null) return null;
        return s.replace("\\u0026", "&")
                .replace("\\u003d", "=")
                .replace("\\/", "/")
                .replace("\\\"", "\"")
                .replace("\\n", "\n")
                .replace("\\r", "")
                .replace("\\t", "\t");
    }
    public String resolveDirectStoreUrl(String catalogId, String immersiveToken, String productId, String query, String preferredSource) {
        try {
            StringBuilder url = new StringBuilder("https://api.scrape.do/plugin/google/shopping/product")
                    .append("?token=").append(enc(token))
                    .append("&google_domain=").append(enc(googleDomain))
                    .append("&hl=").append(enc(hl))
                    .append("&gl=").append(enc(gl));

            if (catalogId != null && !catalogId.isBlank()) {
                url.append("&catalog_id=").append(enc(catalogId));
            } else if (immersiveToken != null && !immersiveToken.isBlank()) {
                url.append("&immersive_product_page_token=").append(enc(immersiveToken));
            } else if (productId != null && !productId.isBlank()) {
                url.append("&product_id=").append(enc(productId));
            } else {
                return null;
            }

            if (query != null && !query.isBlank()) {
                url.append("&q=").append(enc(query));
            }

            HttpRequest request = HttpRequest.newBuilder(URI.create(url.toString()))
                    .timeout(Duration.ofSeconds(30))
                    .GET()
                    .build();

            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return null;
            }

            // Look for seller objects with "link": "https://..." (excluding google.com links)
            Pattern p = Pattern.compile("\"link\"\\s*:\\s*\"(https?:\\\\/\\\\/[^\"\\\\]+)\"");
            Matcher m = p.matcher(response.body());
            String firstNonGoogleLink = null;
            while (m.find()) {
                String candidate = unescapeJson(m.group(1));
                if (candidate == null || candidate.contains("google.com")) continue;
                if (firstNonGoogleLink == null) {
                    firstNonGoogleLink = candidate;
                }
                if (preferredSource != null && !preferredSource.isBlank()) {
                    String hostHint = preferredSource.toLowerCase().replaceAll("[^a-z0-9]", "");
                    if (!hostHint.isEmpty() && candidate.toLowerCase().replaceAll("[^a-z0-9]", "").contains(hostHint)) {
                        return candidate;
                    }
                }
            }
            return firstNonGoogleLink;
        } catch (Exception e) {
            return null;
        }
    }
}
package com.shoealert.rules;

import com.shoealert.model.DealAlert;
import com.shoealert.model.ShoeItem;
import java.util.*;

public class DealEvaluator {

    private static final List<String> SHOE_KEYWORDS = List.of(
            "running", "sneaker", "sneakers", "trainer", "trainers", "walking",
            "pegasus", "air", "dunk", "jordan", "ultraboost", "samba", "gazelle",
            "gel", "kayano", "nimbus", "574", "990", "velocity", "nitro", "court"
    );

    private final List<String> targetBrands;
    private final double minDropPercent;
    private final double maxDealPrice;
    private final int maxSimilarDeals;

    public DealEvaluator(List<String> targetBrands, double minDropPercent, double maxDealPrice, int maxSimilarDeals) {
        this.targetBrands = targetBrands.stream()
                .map(b -> b.toLowerCase(Locale.ROOT).trim())
                .filter(b -> !b.isBlank())
                .toList();
        this.minDropPercent = minDropPercent;
        this.maxDealPrice = maxDealPrice;
        this.maxSimilarDeals = Math.max(0, maxSimilarDeals);
    }

    public String matchBrand(ShoeItem item) {
        String hay = (item.title() + " " + item.source()).toLowerCase(Locale.ROOT);
        for (String brand : targetBrands) {
            if (hay.contains(brand)) {
                return brand;
            }
        }
        return null;
    }

    public Optional<DealAlert> evaluate(
            ShoeItem item,
            Double previousPrice,
            Double lastAlertedPrice,
            List<ShoeItem> allBatchItems
    ) {
        String matchedBrand = matchBrand(item);
        if (matchedBrand == null) {
            return Optional.empty();
        }

        double dropFromPrev = 0.0;
        if (previousPrice != null && previousPrice > 0 && item.price() < previousPrice) {
            dropFromPrev = ((previousPrice - item.price()) / previousPrice) * 100.0;
        }

        double dropFromOld = item.discountPercentFromOldPrice();
        double effectiveDrop = Math.max(dropFromPrev, dropFromOld);

        boolean meetsDropRule = minDropPercent == 0 || (minDropPercent > 0 && effectiveDrop >= minDropPercent);
        boolean meetsPriceCap = maxDealPrice > 0 && item.price() <= maxDealPrice;

        if (!meetsDropRule && !meetsPriceCap) {
            return Optional.empty();
        }

        // Allow alert when minDropPercent is 0 for testing; otherwise require lower price than last alert
        if (minDropPercent > 0 && lastAlertedPrice != null && item.price() >= lastAlertedPrice) {
            return Optional.empty();
        }

        // Prevent duplicate alerts unless price dropped further than last alerted price
        if (lastAlertedPrice != null && item.price() >= lastAlertedPrice) {
            return Optional.empty();
        }

        String reason;
        if (meetsDropRule && meetsPriceCap) {
            reason = String.format("%.1f%% drop & <= %.0f", effectiveDrop, maxDealPrice);
        } else if (meetsDropRule) {
            reason = String.format("%.1f%% price drop", effectiveDrop);
        } else {
            reason = String.format("Price <= %.0f", maxDealPrice);
        }

        List<ShoeItem> similar = findSimilarDeals(item, matchedBrand, allBatchItems);
        return Optional.of(new DealAlert(item, matchedBrand, effectiveDrop, reason, similar));
    }

    private List<ShoeItem> findSimilarDeals(ShoeItem target, String brand, List<ShoeItem> batch) {
        if (maxSimilarDeals == 0 || batch == null || batch.isEmpty()) {
            return List.of();
        }
        String targetLower = target.title().toLowerCase(Locale.ROOT);
        Set<String> targetWords = new HashSet<>();
        for (String kw : SHOE_KEYWORDS) {
            if (targetLower.contains(kw)) targetWords.add(kw);
        }

        return batch.stream()
                .filter(other -> !other.id().equals(target.id()))
                .filter(other -> {
                    String otherHay = (other.title() + " " + other.source()).toLowerCase(Locale.ROOT);
                    boolean sameBrand = otherHay.contains(brand);
                    boolean sharedKeyword = targetWords.stream().anyMatch(otherHay::contains);
                    boolean similarPriceBand = other.price() >= target.price() * 0.75 && other.price() <= target.price() * 1.25;
                    return (sameBrand && (sharedKeyword || similarPriceBand)) || (sharedKeyword && similarPriceBand);
                })
                .sorted(Comparator.comparingDouble(ShoeItem::price))
                .limit(maxSimilarDeals)
                .toList();
    }
}
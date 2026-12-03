package com.shoealert.model;

public record ShoeItem(
        String id,
        String title,
        String source,
        double price,
        Double oldPrice,
        String link,
        String tag,
        Double rating,
        Integer reviews,
        String catalogId,
        String immersiveToken
) {
    public double discountPercentFromOldPrice() {
        if (oldPrice == null || oldPrice <= 0 || price <= 0 || price >= oldPrice) {
            return 0.0;
        }
        return ((oldPrice - price) / oldPrice) * 100.0;
    }
}
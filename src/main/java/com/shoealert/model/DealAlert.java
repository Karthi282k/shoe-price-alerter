package com.shoealert.model;

import java.util.List;

public record DealAlert(
        ShoeItem item,
        String matchedBrand,
        double dropPercent,
        String reason,
        List<ShoeItem> similarDeals
) {}
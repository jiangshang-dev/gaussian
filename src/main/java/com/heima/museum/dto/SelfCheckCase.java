package com.heima.museum.dto;

public record SelfCheckCase(
        String name,
        String status,
        String hallName,
        String artifactName,
        Double positionError,
        Double yawErrorDeg,
        Double confidence,
        boolean pass,
        String detail
) {
}

package com.heima.museum.dto;

public record GuideRequest(
        String question,
        String status,
        String hallName,
        String artifactId,
        boolean occluded,
        Double confidence
) {
}

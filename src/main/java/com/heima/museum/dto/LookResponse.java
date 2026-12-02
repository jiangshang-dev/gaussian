package com.heima.museum.dto;

public record LookResponse(Coordinates coordinates, LocalizationResult localization, GuideResponse guide) {
}

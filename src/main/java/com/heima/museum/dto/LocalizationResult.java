package com.heima.museum.dto;

import com.heima.museum.catalog.Pose;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LocalizationResult {

    private String status;
    private String origin;
    private String hallId;
    private String hallName;
    private Pose pose;
    /** 和 pose 同一套数。失定位时 known=false，坐标为 null，字段仍会返回。 */
    private Coordinates coordinates;
    private Double confidence;
    private Double matchScore;
    private Double margin;
    private boolean tracking;
    private ArtifactHit artifact;
    private List<Candidate> candidates;
    private List<Stage> stages;
    private Strategy strategy;
    private String advice;
    /** 配准到的重建照片，例如 img_035.jpg。没有配准时为空。 */
    private String referenceImage;
    private Double positionError;
    private Double yawErrorDeg;

    public record Stage(String key, String title, String detail) {
    }

    public record ArtifactHit(String id, String name, String era, String summary,
                              double distance, double confidence, boolean occluded) {
    }

    public record Candidate(String hallId, String hallName, double x, double y, double yaw, double score) {
    }

    public record Strategy(double lightingPenalty, double appearanceWeight, double structureWeight,
                           double personRatio, double glare, List<String> staticRegions) {
    }
}

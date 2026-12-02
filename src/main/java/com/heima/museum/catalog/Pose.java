package com.heima.museum.catalog;

/**
 * 平面位姿。yaw 为弧度，0 朝向 +x，逆时针为正。
 */
public record Pose(double x, double y, double yaw) {
}

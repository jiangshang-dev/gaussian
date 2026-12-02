package com.heima.museum.localize;

import com.heima.museum.catalog.MuseumMap;

/**
 * 不启动 Spring，直接看五组场景能不能定位。
 * java -cp target/classes com.heima.museum.localize.LocalizationMain
 */
public final class LocalizationMain {

    private LocalizationMain() {
    }

    public static void main(String[] args) {
        var cases = LocalizationSelfCheck.run(MuseumMap.create());
        int pass = 0;
        for (var item : cases) {
            System.out.printf("%s | %s | %s | %s | err=%s m | yaw=%s° | %s%n",
                    item.pass() ? "PASS" : "FAIL",
                    item.name(),
                    item.status(),
                    item.artifactName(),
                    item.positionError(),
                    item.yawErrorDeg(),
                    item.detail());
            if (item.pass()) {
                pass++;
            }
        }
        System.out.printf("自检 %d/%d%n", pass, cases.size());
        if (pass != cases.size()) {
            System.exit(1);
        }
    }
}

package com.abdurazaaqmohammed.utils;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Host regression. Include android.jar on the classpath for DeviceSpecsUtil's Android types. */
public final class DeviceSelectionTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class Names extends AbstractList<String> {
        int reads;
        @Override public int size() { return 2048; }
        @Override public String get(int i) {
            reads++;
            return i + "/config." + (i % 2 == 0 ? "x86_64" : "x86") + ".apk";
        }
    }

    public static void main(String[] args) {
        List<String> splits = Arrays.asList("base.apk", "base-master.apk", "config.x86.apk",
                "config.x86_64.apk", "base-arm64_v8a.apk", "config.en-rGB.apk", "config.fr.apk",
                "config.b+en+US.apk", "base-hdpi.apk", "en/config.xxhdpi.apk", "two/config.xxhdpi.apk");
        DeviceSpecsUtil.Selection matches = new DeviceSpecsUtil.Selection(splits, "x86_64", "hdpi", "en");
        List<String> expected = Arrays.asList("base.apk", "base-master.apk", "config.x86_64.apk",
                "config.en-rGB.apk", "config.b+en+US.apk", "base-hdpi.apk");
        for (String name : splits) check(matches.includes(name) == expected.contains(name), name);
        check(matches.language("config.en-rGB.apk") && !matches.language("en/config.xxhdpi.apk"), "language");
        check(matches.density("base-hdpi.apk") && !matches.density("en/config.xxhdpi.apk"), "density");
        System.out.println("PASS exact ABI, density, locale and nested paths");

        for (int pass = 0; pass < 2; pass++) {
            Collections.reverse(splits);
            matches = new DeviceSpecsUtil.Selection(splits, "riscv64", "mdpi", "fr");
            check(matches.architecture("config.x86.apk") && matches.architecture("config.x86_64.apk")
                    && matches.architecture("base-arm64_v8a.apk"), "missing ABI fallback");
            check(matches.density("en/config.xxhdpi.apk") && matches.density("two/config.xxhdpi.apk")
                    && !matches.density("base-hdpi.apk"), "incomplete density fallback");
        }
        System.out.println("PASS all ABI and tied density fallbacks in both archive orders");

        Names names = new Names();
        matches = new DeviceSpecsUtil.Selection(names, "x86_64", "hdpi", "en");
        for (int i = 0; i < names.size(); i += 2) {
            check(matches.architecture(i + "/config.x86_64.apk"), "missing match");
            check(!matches.includes((i + 1) + "/config.x86.apk"), "wrong ABI");
        }
        check(names.reads == names.size(), "repeated archive traversal: " + names.reads);
        System.out.println("PASS 2048 splits; input reads=" + names.reads + " including all lookups");
    }
}

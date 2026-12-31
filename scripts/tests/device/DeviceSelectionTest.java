package com.abdurazaaqmohammed.utils;

import java.util.AbstractList;
import java.util.ArrayList;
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
                "config.en-rGB.apk", "config.b+en+US.apk", "base-hdpi.apk",
                "en/config.xxhdpi.apk", "two/config.xxhdpi.apk");
        for (String name : splits) check(matches.includes(name) == expected.contains(name), name);
        check(matches.language("config.en-rGB.apk") && !matches.language("en/config.xxhdpi.apk"), "language");
        check(matches.density("base-hdpi.apk") && matches.density("en/config.xxhdpi.apk"), "density");
        System.out.println("PASS exact ABI, density, locale and nested paths");

        List<String> regional = Arrays.asList("config.b+es+Latn+MX.apk", "config.b+es+419.apk",
                "base-b+es+Latn+MX.apk", "base.config.b+es+419.apk", "base-es-r419.apk",
                "config.es_rMX.apk", "config.es-r419.apk");
        List<String> malformed = Arrays.asList("config.b+es+MX+Latn.apk", "config.es-419.apk",
                "config.es_rMX-extra.apk", "config.b+zz+Latn+MX.apk");
        List<String> locales = new ArrayList<>(regional);
        locales.addAll(malformed);
        matches = new DeviceSpecsUtil.Selection(locales, "x86", "hdpi", "es");
        DeviceSpecsUtil.Selection other = new DeviceSpecsUtil.Selection(locales, "x86", "hdpi", "en");
        for (String name : regional)
            check(matches.language(name) && !other.includes(name), "regional language: " + name);
        for (String name : malformed)
            check(!matches.language(name) && other.includes(name), "unknown qualifier: " + name);
        System.out.println("PASS BCP47 and legacy regions, malformed and unknown qualifiers");

        for (String pair : Arrays.asList("id/in", "he/iw", "yi/ji")) {
            String[] codes = pair.split("/");
            List<String> aliases = Arrays.asList("config." + codes[0] + ".apk", "base-b+" + codes[1] + ".apk");
            other = new DeviceSpecsUtil.Selection(aliases, "x86", "hdpi", "en");
            for (String code : codes) {
                matches = new DeviceSpecsUtil.Selection(aliases, "x86", "hdpi", code);
                for (String name : aliases)
                    check(matches.language(name) && !other.includes(name), code + ": " + name);
            }
        }
        System.out.println("PASS legacy and modern language aliases in both directions");

        check(!DeviceSpecsUtil.isArchitecture("feature.foox86.apk")
                && !DeviceSpecsUtil.isArchitecture("config.mipsum.apk"), "incidental ABI substring");
        check("x86_64".equals(DeviceSpecsUtil.extractAbi("split_feature_x86-64.apk"))
                && "arm64-v8a".equals(DeviceSpecsUtil.extractAbi("camera-arm64.v8a.apk")), "feature ABI aliases");

        List<String> features = Arrays.asList("split_feature_camera.apk", "config.unknown.apk",
                "split_feature_x86.apk", "split_feature_en.apk", "split_feature_hdpi.apk",
                "config.camera_x86.apk", "config.camera-en.apk", "config.camera-hdpi.apk",
                "config.zz.apk", "config.xyz.apk", "split.camera.apk");
        List<String> mixed = new ArrayList<>(splits);
        mixed.addAll(features);
        mixed.addAll(Arrays.asList("split_config.fr.apk", "split.config.x86.apk",
                "base.config.xxhdpi.apk", "split_config.en.apk", "split.config.x86_64.apk"));
        for (int pass = 0; pass < 2; pass++) {
            matches = new DeviceSpecsUtil.Selection(mixed, "x86_64", "hdpi", "en");
            for (String feature : features) {
                check(matches.includes(feature), "dropped unknown/feature: " + feature);
                check(!matches.architecture(feature) && !matches.density(feature)
                        && !matches.language(feature), "feature classified as config: " + feature);
            }
            check(!DeviceSpecsUtil.isBaseApk("split_feature_camera.apk"), "feature became base");
            check(!DeviceSpecsUtil.isBaseApk("config.unknown.apk"), "unknown config became base");
            check(!matches.includes("split_config.fr.apk"), "wrong split locale");
            check(!matches.includes("split.config.x86.apk"), "wrong split ABI");
            check(!matches.includes("base.config.xxhdpi.apk"), "wrong base density");
            check(matches.language("split_config.en.apk"), "split config locale");
            check(matches.architecture("split.config.x86_64.apk"), "split config ABI");
            Collections.reverse(mixed);
        }
        System.out.println("PASS unknown and feature splits retained; whole qualifiers filtered in both orders");

        for (int pass = 0; pass < 2; pass++) {
            Collections.reverse(splits);
            matches = new DeviceSpecsUtil.Selection(splits, "riscv64", "mdpi", "fr");
            check(matches.architecture("config.x86.apk") && matches.architecture("config.x86_64.apk")
                    && matches.architecture("base-arm64_v8a.apk"), "missing ABI fallback");
            check(matches.density("en/config.xxhdpi.apk") && matches.density("two/config.xxhdpi.apk")
                    && matches.density("base-hdpi.apk"), "incomplete density fallback");
        }
        System.out.println("PASS all ABI and tied density fallbacks in both archive orders");

        List<String> universals = Arrays.asList("config.nodpi.apk", "nested/base-anydpi.apk",
                "nested/split_config.nodpi.apk", "nested/split.config.anydpi.apk",
                "nested/base.config.nodpi.apk");
        List<String> incidental = Arrays.asList("split_feature_nodpi.apk", "config.camera-anydpi.apk",
                "config.nodpi-extra.apk", "nested/split_feature_anydpi.apk");
        List<String> numeric = Arrays.asList("config.hdpi.apk", "one/config.xxhdpi.apk",
                "two/base.config.xxhdpi.apk");
        List<String> universalMixed = new ArrayList<>(Arrays.asList("base.apk"));
        universalMixed.addAll(universals);
        universalMixed.addAll(incidental);
        universalMixed.addAll(numeric);
        for (int pass = 0; pass < 2; pass++) {
            for (String deviceDensity : Arrays.asList("hdpi", "mdpi")) {
                matches = new DeviceSpecsUtil.Selection(universalMixed, "x86_64", deviceDensity, "en");
                for (String name : universals) {
                    check(matches.includes(name) && matches.density(name), "lost universal: " + name);
                }
                for (String name : numeric) {
                    check(matches.density(name) && matches.includes(name),
                            "universal changed numeric selection: " + deviceDensity + ": " + name);
                }
                for (String name : incidental) {
                    check(matches.includes(name) && !matches.density(name),
                            "incidental universal classified as density: " + name);
                }
            }
            matches = new DeviceSpecsUtil.Selection(universals, "x86_64", "hdpi", "en");
            for (String name : universals)
                check(matches.includes(name) && matches.density(name), "only universal lost: " + name);
            Collections.reverse(universalMixed);
            Collections.reverse(universals);
        }
        System.out.println("PASS universal densities with exact, tied fallback and no numeric splits in both orders");

        List<String> grouped = new ArrayList<>(Arrays.asList(
                "base/config.hdpi.apk", "base/config.xxxhdpi.apk",
                "feature/config.mdpi.apk", "feature/config.xxhdpi.apk",
                "feature/base-xxhdpi.apk", "other/config.ldpi.apk", "other/config.xhdpi.apk",
                "config.mdpi.apk", "base-hdpi.apk", "split_config.hdpi.apk", "config.xxxhdpi.apk",
                "config.nodpi.apk", "base-anydpi.apk",
                "feature/config.nodpi.apk", "other/config.anydpi.apk",
                "mixed/path/config.hdpi.apk", "mixed\\path\\config.xxhdpi.apk",
                "mixed\\path/base-hdpi.apk", "mixed/path\\config.nodpi.apk",
                "fallback/path/config.mdpi.apk", "fallback\\path\\config.xxhdpi.apk",
                "fallback/path\\base-xxhdpi.apk", "fallback\\path/config.anydpi.apk",
                "rank/config.xxxhdpi.apk", "rank/config.tvdpi.apk"));
        List<String> groupedExpected = Arrays.asList(
                "base/config.hdpi.apk", "feature/config.xxhdpi.apk", "feature/base-xxhdpi.apk",
                "other/config.xhdpi.apk", "base-hdpi.apk", "split_config.hdpi.apk",
                "config.nodpi.apk", "base-anydpi.apk",
                "feature/config.nodpi.apk", "other/config.anydpi.apk",
                "mixed/path/config.hdpi.apk", "mixed\\path/base-hdpi.apk", "mixed/path\\config.nodpi.apk",
                "fallback\\path\\config.xxhdpi.apk", "fallback/path\\base-xxhdpi.apk",
                "fallback\\path/config.anydpi.apk", "rank/config.tvdpi.apk");
        for (int pass = 0; pass < 2; pass++) {
            matches = new DeviceSpecsUtil.Selection(grouped, "x86_64", "hdpi", "en");
            for (String name : grouped) {
                boolean selected = groupedExpected.contains(name);
                check(matches.density(name) == selected && matches.includes(name) == selected,
                        "per-directory density: " + name);
            }
            Collections.reverse(grouped);
        }
        System.out.println("PASS per-directory exact/fallback ranks, root aliases, universal and mixed separators in both orders");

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

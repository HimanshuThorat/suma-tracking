package com.sumasoft.tracking.security;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Browser, version, system and device type read from the User-Agent text (Step 45).
 * This is only a description for people to read. It is never proof of who someone is:
 * the trusted-device token is what identifies a device.
 */
public record DeviceInfo(String browser, String browserVersion, String os, String deviceType) {

    private static final Pattern VERSION = Pattern.compile("(Edg|OPR|Firefox|Chrome|CriOS|FxiOS|Version)/(\\d+)");

    public static DeviceInfo parse(String ua) {
        if (ua == null || ua.isBlank()) {
            return new DeviceInfo("Unknown", "", "Unknown", "DESKTOP");
        }
        String u = ua;
        String browser;
        String key;
        if (u.contains("Edg/")) { browser = "Edge"; key = "Edg"; }
        else if (u.contains("OPR/")) { browser = "Opera"; key = "OPR"; }
        else if (u.contains("Firefox/") || u.contains("FxiOS/")) { browser = "Firefox"; key = u.contains("FxiOS/") ? "FxiOS" : "Firefox"; }
        else if (u.contains("Chrome/") || u.contains("CriOS/")) { browser = "Chrome"; key = u.contains("CriOS/") ? "CriOS" : "Chrome"; }
        else if (u.contains("Safari/")) { browser = "Safari"; key = "Version"; }
        else if (u.toLowerCase(Locale.ROOT).contains("postman") || u.toLowerCase(Locale.ROOT).contains("curl")) { browser = "Script/tool"; key = ""; }
        else { browser = "Other"; key = ""; }
        String version = "";
        Matcher m = VERSION.matcher(u);
        while (m.find()) {
            if (m.group(1).equals(key)) {
                version = m.group(2);
                break;
            }
        }
        String os;
        if (u.contains("Windows NT")) os = "Windows";
        else if (u.contains("Android")) os = "Android";
        else if (u.contains("iPhone") || u.contains("iPad") || u.contains("iPod")) os = "iOS";
        else if (u.contains("Mac OS X") || u.contains("Macintosh")) os = "macOS";
        else if (u.contains("CrOS")) os = "ChromeOS";
        else if (u.contains("Linux")) os = "Linux";
        else os = "Unknown";
        String type;
        if (u.contains("iPad") || (u.contains("Android") && !u.contains("Mobile")) || u.contains("Tablet")) type = "TABLET";
        else if (u.contains("Mobi") || u.contains("iPhone") || u.contains("Android")) type = "MOBILE";
        else type = "DESKTOP";
        return new DeviceInfo(browser, version, os, type);
    }

    public String label() {
        return browser + (browserVersion.isEmpty() ? "" : " " + browserVersion) + " on " + os;
    }
}

package com.notifyeverything;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Host-side regression tests for the parser and report escaping; no Android SDK required. */
public final class EngineTest {
    public static void main(String[] args) throws Exception {
        List<String> fixture = Arrays.asList(
            "NotificationChannel{mId='outside', mDeleted=false, x=0}",
            "PackagePreferences:", "  AppSettings: com.example (10157)",
            "    NotificationChannel{mId='active', mDeleted=false, x=0}",
            "    NotificationChannel{mId='deleted', mDeleted=true, x=0}",
            "  AppSettings: com.example (30157)",
            "    NotificationChannel{mId='sandbox', mDeleted=false, x=0}",
            "Restored without uid:", "NotificationChannel{mId='outside', mDeleted=false, x=0}");
        Map<String,Integer> actual = Engine.dumpInventory(fixture);
        check(actual.size() == 2 && actual.get("com.example 10157") == 1
            && actual.get("com.example 30157") == 1, "scope, deleted channels and PCC");
        try {
            Engine.dumpInventory(fixture.subList(0, 7));
            throw new AssertionError("truncated section accepted");
        } catch (IOException expected) { /* Fail closed. */ }
        check(!Engine.safe("a\nb\r\u202e").contains("\n"), "report injection");
        check(Engine.safe("a\nb\r\u202e").equals("a\\u000ab\\u000d\\u202e"), "escape controls");
        if (args.length == 1) {
            byte[] bytes = Files.readAllBytes(Paths.get(args[0]));
            String dump = new String(bytes, bytes.length > 1 && ((bytes[0] & 255) == 255 || (bytes[0] & 255) == 254)
                ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8);
            Map<String,Integer> real = Engine.dumpInventory(Arrays.asList(dump.split("\\R")));
            int count = real.values().stream().mapToInt(Integer::intValue).sum();
            System.out.println("External fixture: " + count + " live channels, " + real.size() + " preference pairs");
        }
        System.out.println("Engine parser tests passed");
    }
    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }
}

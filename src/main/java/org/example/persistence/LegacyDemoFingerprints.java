/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.persistence;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

public final class LegacyDemoFingerprints {
    private LegacyDemoFingerprints() { }
    public static boolean payment(String canonical,String stored) { return matches(canonical,stored,new String[]{"APPROVE","DECLINE","ERROR"}); }
    public static boolean deviceTest(String canonical,String stored) { return matches(canonical,stored,new String[]{"PASS","FAIL"}); }
    private static boolean matches(String canonical,String stored,String[] suffixes) {
        try {
            for(String suffix:suffixes) if(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((canonical+suffix).getBytes(StandardCharsets.UTF_8))).equals(stored)) return true;
            return false;
        } catch(java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
}

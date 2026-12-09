/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.security;

import java.math.BigDecimal;
import java.util.List;

public final class Accessibility {
    private Accessibility() { }
    public enum Finding { ELIGIBLE, UNAUTHORIZED, NEEDS_REVIEW }
    public record Permit(String reference,String user,String plate,long from,long until,Long revokedAt,long revision) { }
    public record Vehicle(long session,String user,String plate,String spot,String state,boolean verified) { }
    public record Assessment(Finding finding,String reason,String fingerprint) { }
    public record Check(long id,long caseId,long session,String spot,String plate,long at,String actor,String presented,
                        Finding finding,String explanation,String evidence,String reviewer,Long reviewedAt) { }
    public record Result(String status,Long caseId,Long reference,String message) { }
    public record Snapshot(long run,long at,List<Vehicle> vehicles,List<Permit> permits,List<Check> checks,BigDecimal fine,String currency,String policy) { }
}

/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.model;

// The parking space and directions returned for a successful allocation.
public record AllocationResult(String zoneId, String spotId, String directions) {
}

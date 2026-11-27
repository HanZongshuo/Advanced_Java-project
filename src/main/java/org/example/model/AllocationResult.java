package org.example.model;

/** The parking space and directions returned for a successful allocation. */
public record AllocationResult(String zoneId, String spotId, String directions) {
}

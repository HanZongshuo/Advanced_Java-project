/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.model;

//A parking user whose subscription number may be absent.
public record User(String userId, UserType userType, String subscriptionNumber) {
    public enum UserType {
        OCCASIONAL,
        SUBSCRIBER,
        AIRPORT_EMPLOYEE,
        AIRLINE_STAFF,
        PROFESSIONAL_TRANSPORT_OPERATOR
    }
}

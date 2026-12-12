/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.bootstrap;

/** Implement this factory to supply different devices, payment processing or application time. */
public interface RuntimeProvider {
    RuntimeProfile create();
}

/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.time;

/** Elapsed whole application seconds since the previous sample. Reset when resuming after a pause. */
public interface TimeController {
    long elapsedSeconds(double multiplier);
    void reset();
}

/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.settlement;

import java.io.IOException;
import java.util.Properties;

public record AutomaticPolicy(long subscriptionRetry,long monthlyRetry,int maximumFailures) {
    public AutomaticPolicy {
        if(subscriptionRetry<1 || subscriptionRetry>86400 || monthlyRetry<1 || monthlyRetry>86400 || maximumFailures<1 || maximumFailures>10)
            throw new IllegalArgumentException("Invalid automatic collection retry rules");
    }
    public static AutomaticPolicy defaults() throws IOException {
        var p=new Properties();
        try(var input=AutomaticPolicy.class.getResourceAsStream("/automatic-settlement.properties")) {
            if(input==null) throw new IOException("Missing automatic-settlement.properties"); p.load(input);
        }
        return new AutomaticPolicy(Long.parseLong(p.getProperty("subscription.retry.seconds")),
                Long.parseLong(p.getProperty("monthly.retry.seconds")),Integer.parseInt(p.getProperty("maximum.failed.attempts")));
    }
}

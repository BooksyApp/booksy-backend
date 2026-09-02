package com.booksy.platform.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Rates carried over from the gateway's RateLimiterConfig: public 20/s burst 30,
 * auth 5/s burst 10 (anti-brute-force), authenticated API 60/s burst 100.
 */
@Component
@ConfigurationProperties(prefix = "rate-limit")
public class RateLimitProperties {

    private boolean enabled = true;
    private Bucket auth = new Bucket(5, 10);
    private Bucket publicApi = new Bucket(20, 30);
    private Bucket api = new Bucket(60, 100);

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public Bucket getAuth() { return auth; }
    public void setAuth(Bucket auth) { this.auth = auth; }

    /** Bound to the `rate-limit.public` key; `public` is a Java keyword so the field differs. */
    public Bucket getPublic() { return publicApi; }
    public void setPublic(Bucket publicApi) { this.publicApi = publicApi; }

    public Bucket getApi() { return api; }
    public void setApi(Bucket api) { this.api = api; }

    public static class Bucket {
        private int replenishPerSecond;
        private int burst;

        public Bucket() {}
        public Bucket(int replenishPerSecond, int burst) {
            this.replenishPerSecond = replenishPerSecond;
            this.burst = burst;
        }
        public int getReplenishPerSecond() { return replenishPerSecond; }
        public void setReplenishPerSecond(int v) { this.replenishPerSecond = v; }
        public int getBurst() { return burst; }
        public void setBurst(int v) { this.burst = v; }
    }
}

package iped.engine.webapi.filter;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Immutable operational and security configuration for the IPED Web API server.
 */
public final class ApiSecurityConfig {

    public static final int DEFAULT_MAX_SEARCH_LIMIT = 1000;
    public static final String ENV_API_TOKEN = "IPED_API_TOKEN";

    private final String apiToken;
    private final boolean readOnly;
    private final Set<String> corsOrigins;
    private final int maxSearchLimit;
    private final long startedAtMillis;

    public ApiSecurityConfig(String apiToken, boolean readOnly, Set<String> corsOrigins, int maxSearchLimit) {
        this.apiToken = (apiToken != null && !apiToken.isEmpty()) ? apiToken : null;
        this.readOnly = readOnly;
        if (corsOrigins == null || corsOrigins.isEmpty()) {
            this.corsOrigins = Collections.emptySet();
        } else {
            Set<String> normalized = new LinkedHashSet<>();
            for (String origin : corsOrigins) {
                if (origin != null) {
                    String trimmed = origin.trim();
                    if (!trimmed.isEmpty()) {
                        normalized.add(trimmed);
                    }
                }
            }
            this.corsOrigins = Collections.unmodifiableSet(normalized);
        }
        if (maxSearchLimit <= 0) {
            throw new IllegalArgumentException("maxSearchLimit must be positive, got: " + maxSearchLimit);
        }
        this.maxSearchLimit = maxSearchLimit;
        this.startedAtMillis = System.currentTimeMillis();
    }

    public static ApiSecurityConfig defaultConfig() {
        String envToken = System.getenv(ENV_API_TOKEN);
        return new ApiSecurityConfig(envToken, false, Collections.emptySet(), DEFAULT_MAX_SEARCH_LIMIT);
    }

    public static Set<String> parseCorsOrigins(String raw) {
        if (raw == null || raw.isBlank()) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }

    public String getApiToken() {
        return apiToken;
    }

    public boolean hasApiToken() {
        return apiToken != null && !apiToken.isEmpty();
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    public Set<String> getCorsOrigins() {
        return corsOrigins;
    }

    public boolean isCorsEnabled() {
        return !corsOrigins.isEmpty();
    }

    public boolean isWildcardCors() {
        return corsOrigins.contains("*");
    }

    public boolean isOriginAllowed(String origin) {
        if (origin == null || origin.isBlank() || corsOrigins.isEmpty()) {
            return false;
        }
        return corsOrigins.contains("*") || corsOrigins.contains(origin);
    }

    public int getMaxSearchLimit() {
        return maxSearchLimit;
    }

    public long getStartedAtMillis() {
        return startedAtMillis;
    }

    public long getUptimeMs() {
        return Math.max(0L, System.currentTimeMillis() - startedAtMillis);
    }
}

package iped.engine.webapi.filter;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Immutable operational and security configuration for the IPED Web API server.
 */
public final class ApiSecurityConfig {

    public static final int DEFAULT_MAX_SEARCH_LIMIT = 1000;
    public static final int DEFAULT_TEXT_CACHE_MAX_MB = 512;
    public static final int DEFAULT_TEXT_PARSE_TIMEOUT_SEC = 60;
    public static final String ENV_API_TOKEN = "IPED_API_TOKEN";

    private final String apiToken;
    private final boolean readOnly;
    private final Set<String> corsOrigins;
    private final int maxSearchLimit;
    private final Path textCacheDir;
    private final int textCacheMaxMb;
    private final int textParseTimeoutSec;
    private final long startedAtMillis;

    public ApiSecurityConfig(String apiToken, boolean readOnly, Set<String> corsOrigins, int maxSearchLimit) {
        this(apiToken, readOnly, corsOrigins, maxSearchLimit, null, DEFAULT_TEXT_CACHE_MAX_MB,
                DEFAULT_TEXT_PARSE_TIMEOUT_SEC);
    }

    public ApiSecurityConfig(String apiToken, boolean readOnly, Set<String> corsOrigins, int maxSearchLimit,
            Path textCacheDir, int textCacheMaxMb, int textParseTimeoutSec) {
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
        if (textCacheMaxMb <= 0) {
            throw new IllegalArgumentException("textCacheMaxMb must be positive, got: " + textCacheMaxMb);
        }
        if (textParseTimeoutSec <= 0) {
            throw new IllegalArgumentException("textParseTimeoutSec must be positive, got: " + textParseTimeoutSec);
        }
        this.maxSearchLimit = maxSearchLimit;
        this.textCacheDir = textCacheDir;
        this.textCacheMaxMb = textCacheMaxMb;
        this.textParseTimeoutSec = textParseTimeoutSec;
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

    public Path getTextCacheDir() {
        return textCacheDir;
    }

    public int getTextCacheMaxMb() {
        return textCacheMaxMb;
    }

    public int getTextParseTimeoutSec() {
        return textParseTimeoutSec;
    }

    public long getStartedAtMillis() {
        return startedAtMillis;
    }

    public long getUptimeMs() {
        return Math.max(0L, System.currentTimeMillis() - startedAtMillis);
    }
}

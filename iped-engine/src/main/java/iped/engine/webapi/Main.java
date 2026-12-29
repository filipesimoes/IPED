package iped.engine.webapi;

import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.Set;
import java.util.logging.ConsoleHandler;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.jersey.grizzly2.httpserver.GrizzlyHttpServerFactory;
import org.glassfish.jersey.server.ResourceConfig;
import org.json.simple.parser.ParseException;

import io.swagger.jaxrs.config.BeanConfig;
import io.swagger.models.Swagger;
import io.swagger.models.auth.ApiKeyAuthDefinition;
import io.swagger.models.auth.In;
import iped.engine.Version;
import iped.engine.data.IPEDSource;
import iped.engine.preview.PreviewRepositoryManager;
import iped.engine.webapi.filter.ApiSecurityConfig;
import iped.engine.webapi.mcp.McpDispatcher;
import iped.engine.webapi.mcp.McpStdioServer;

/**
 * Main class.
 *
 */
public class Main {

    private static final Logger LOGGER = Logger.getLogger(Main.class.getName());

    private static volatile ApiSecurityConfig securityConfig = ApiSecurityConfig.defaultConfig();

    public static ApiSecurityConfig getSecurityConfig() {
        return securityConfig;
    }

    public static void setSecurityConfig(ApiSecurityConfig config) {
        securityConfig = config != null ? config : ApiSecurityConfig.defaultConfig();
    }

    public static ResourceConfig createResourceConfig(ApiSecurityConfig config) {
        setSecurityConfig(config);

        String resources = Main.class.getPackageName();
        BeanConfig beanConfig = new BeanConfig() {
            @Override
            public Swagger configure(Swagger swagger) {
                Swagger configured = super.configure(swagger);
                if (configured != null) {
                    configured.addSecurityDefinition("bearerAuth",
                            new ApiKeyAuthDefinition("Authorization", In.HEADER));
                }
                return configured;
            }
        };
        beanConfig.setVersion(Version.APP_VERSION);
        beanConfig.setSchemes(new String[] { "http" });
        beanConfig.setBasePath("/");
        beanConfig.setResourcePackage(resources);
        beanConfig.setScan(true);

        return new ResourceConfig().packages(resources)
                .register(io.swagger.jaxrs.listing.ApiListingResource.class)
                .register(io.swagger.jaxrs.listing.SwaggerSerializers.class);
    }

    /**
     * Starts Grizzly HTTP server exposing JAX-RS resources defined in this
     * application.
     * 
     * @return Grizzly HTTP server.
     * @throws IOException
     * @throws ParseException
     */
    public static HttpServer startServer(String host, int port, String urlToAskSources)
            throws IOException, ParseException {
        return startServer(host, port, urlToAskSources, ApiSecurityConfig.defaultConfig());
    }

    public static HttpServer startServer(String host, int port, String urlToAskSources, ApiSecurityConfig config)
            throws IOException, ParseException {
        ApiSecurityConfig effectiveConfig = config != null ? config : ApiSecurityConfig.defaultConfig();
        warnIfExposedWithoutAuth(host, effectiveConfig);

        final ResourceConfig rc = createResourceConfig(effectiveConfig);

        Sources.init(urlToAskSources);

        // https://stackoverflow.com/questions/26546373/showing-grizzly-exceptions-in-eclipse-console
        Logger l = Logger.getLogger("org.glassfish.grizzly.http.server.HttpHandler");
        l.setLevel(Level.FINE);
        l.setUseParentHandlers(false);
        ConsoleHandler ch = new ConsoleHandler();
        ch.setLevel(Level.ALL);
        l.addHandler(ch);

        // create and start a new instance of grizzly http server
        // exposing the Jersey application at BASE_URI
        return GrizzlyHttpServerFactory.createHttpServer(URI.create("http://" + host + ":" + port), rc);
    }

    private static void warnIfExposedWithoutAuth(String host, ApiSecurityConfig config) {
        if (config.hasApiToken()) {
            return;
        }
        try {
            InetAddress addr = InetAddress.getByName(host);
            if (!addr.isLoopbackAddress()) {
                LOGGER.warning("IPED Web API is binding to non-loopback address '" + host
                        + "' without --api-token (or IPED_API_TOKEN). Consider setting a Bearer token for security.");
            }
        } catch (Exception e) {
            LOGGER.warning("IPED Web API is binding to '" + host
                    + "' without --api-token (or IPED_API_TOKEN). Consider setting a Bearer token for security.");
        }
    }

    /**
     * Main method.
     * 
     * @param args
     * @throws IOException
     */
    public static void main(String[] args) throws Exception {
        // Isolate stdout immediately in --mcp-stdio mode before any logger/Lucene/Tika/SleuthKit init
        PrintStream mcpOut = null;
        boolean mcpStdio = false;
        for (String arg : args) {
            if ("--mcp-stdio".equals(arg)) {
                mcpStdio = true;
                break;
            }
        }
        if (mcpStdio) {
            mcpOut = System.out;
            System.setOut(System.err);
        }

        try {
            String host = "127.0.0.1";
            int port = 8080;
            String urlToAskSources = null;
            String apiToken = System.getenv(ApiSecurityConfig.ENV_API_TOKEN);
            boolean readOnly = false;
            Set<String> corsOrigins = Collections.emptySet();
            int maxSearchLimit = ApiSecurityConfig.DEFAULT_MAX_SEARCH_LIMIT;
            Path textCacheDir = null;
            int textCacheMaxMb = ApiSecurityConfig.DEFAULT_TEXT_CACHE_MAX_MB;
            int textParseTimeoutSec = ApiSecurityConfig.DEFAULT_TEXT_PARSE_TIMEOUT_SEC;

            for (String arg : args) {
                if (arg.startsWith("--host=")) {
                    host = arg.substring("--host=".length());

                } else if (arg.startsWith("--port=")) {
                    port = Integer.parseInt(arg.substring("--port=".length()));

                } else if (arg.startsWith("--sources=")) {
                    urlToAskSources = arg.substring("--sources=".length());

                } else if (arg.startsWith("--api-token=")) {
                    apiToken = arg.substring("--api-token=".length());

                } else if (arg.equals("--read-only")) {
                    readOnly = true;

                } else if (arg.equals("--mcp-stdio")) {
                    mcpStdio = true;

                } else if (arg.startsWith("--cors-origins=")) {
                    corsOrigins = ApiSecurityConfig.parseCorsOrigins(arg.substring("--cors-origins=".length()));

                } else if (arg.startsWith("--max-search-limit=")) {
                    maxSearchLimit = Integer.parseInt(arg.substring("--max-search-limit=".length()));

                } else if (arg.startsWith("--text-cache-dir=")) {
                    String dir = arg.substring("--text-cache-dir=".length()).trim();
                    textCacheDir = dir.isEmpty() ? null : Paths.get(dir);

                } else if (arg.startsWith("--text-cache-max-mb=")) {
                    textCacheMaxMb = Integer.parseInt(arg.substring("--text-cache-max-mb=".length()));

                } else if (arg.startsWith("--text-parse-timeout-sec=")) {
                    textParseTimeoutSec = Integer.parseInt(arg.substring("--text-parse-timeout-sec=".length()));

                } else {
                    printHelp();
                    System.exit(-1);
                }
            }
            if (urlToAskSources == null) {
                System.err.println("missing --sources option");
                printHelp();
                System.exit(-1);
            }
            ApiSecurityConfig config = new ApiSecurityConfig(
                    mcpStdio ? null : apiToken,
                    readOnly,
                    mcpStdio ? Collections.emptySet() : corsOrigins,
                    maxSearchLimit,
                    textCacheDir,
                    textCacheMaxMb,
                    textParseTimeoutSec);

            if (mcpStdio) {
                setSecurityConfig(config);
                try {
                    Sources.init(urlToAskSources);
                    new McpStdioServer(McpDispatcher.createDefault()).run(System.in, mcpOut);
                } finally {
                    closeLoadedResources();
                }
                System.exit(0);
            }

            startServer(host, port, urlToAskSources, config);
            System.out.println(String.format("Jersey app started with WADL available at \n%sapplication.wadl\n",
                    "http://" + host + ":" + port + "/"));
        } catch (Throwable e) {
            LOGGER.log(Level.SEVERE, "Start server failed", e);
            LOGGER.log(Level.SEVERE, "With cause:", e.getCause());
            if (mcpStdio) {
                System.exit(1);
            }
        }
    }

    private static void closeLoadedResources() {
        try {
            if (Sources.multiSource != null) {
                for (IPEDSource src : Sources.multiSource.getAtomicSources()) {
                    try {
                        if (src.getModuleDir() != null) {
                            PreviewRepositoryManager.close(src.getModuleDir());
                        }
                    } catch (Exception ignored) {
                    }
                }
                Sources.multiSource.close();
                Sources.multiSource = null;
            }
        } catch (Exception ignored) {
        }
    }

    public static void printHelp() {
        System.out.println("--sources=(URL|Path)\t\tfile or url with json: {sources: [{id, path}...], configuration}");
        System.out.println("--host=<addr>\t\t\tbind address (default: 127.0.0.1)");
        System.out.println("--port=<port>\t\t\tHTTP port (default: 8080)");
        System.out.println("--api-token=<token>\t\tenable Bearer token auth (or env IPED_API_TOKEN)");
        System.out.println("--read-only\t\t\tblock mutating endpoints with 403 Forbidden (hides/blocks MCP mutations)");
        System.out.println("--mcp-stdio\t\t\trun native MCP server over STDIO instead of starting HTTP server");
        System.out.println("--cors-origins=<list>\t\tcomma-separated allowed origins or '*'");
        System.out.println("--max-search-limit=<n>\t\tmaximum /v2/search page size (default: 1000)");
        System.out.println("--text-cache-dir=<path>\t\tdirectory for persistent /text LRU disk cache (default: temp dir)");
        System.out.println("--text-cache-max-mb=<mb>\tmax size in MB for /text LRU disk cache (default: 512)");
        System.out.println("--text-parse-timeout-sec=<s>\tper-document timeout in seconds for /text parsing (default: 60)");
    }
}

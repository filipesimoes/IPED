package iped.engine.webapi;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import javax.ws.rs.BadRequestException;
import javax.ws.rs.ClientErrorException;
import javax.ws.rs.GET;
import javax.ws.rs.NotFoundException;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.JSONValue;
import org.json.simple.parser.ParseException;
import org.sleuthkit.datamodel.TskCoreException;
import java.util.logging.Logger;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import iped.data.IIPEDSource;
import iped.engine.config.Configuration;
import iped.engine.data.IPEDMultiSource;
import iped.engine.data.IPEDSource;
import iped.engine.webapi.json.DataListJSON;
import iped.engine.webapi.json.SourceJSON;

@Api(value = "Sources")
@Path("sources")
public class Sources {

    private static Logger LOGGER = Logger.getLogger(Sources.class.getName());

    public static volatile IPEDMultiSource multiSource = null;
    public static Map<Integer, String> sourceIntToString = new ConcurrentHashMap<>();
    public static Map<String, Integer> sourceStringToInt = new ConcurrentHashMap<>();
    public static Map<String, String> sourcePathToStringID = new ConcurrentHashMap<>();

    private static final ReentrantReadWriteLock LOCK = new ReentrantReadWriteLock();
    private static final AtomicLong GENERATION = new AtomicLong(0);

    public static long getGeneration() {
        return GENERATION.get();
    }

    public static ReentrantReadWriteLock.ReadLock readLock() {
        return LOCK.readLock();
    }

    public static void init(String urlToAskSources) throws IOException, ParseException {
        JSONObject sourcesConfig = askSources(urlToAskSources);
        String configurationPath = (String) sourcesConfig.get("configuration");
        if (configurationPath != null) {
            LOGGER.info("Using configuration path: " + configurationPath);
            Configuration.getInstance().loadConfigurables(configurationPath, true);
        }

        Map<String, IPEDSource> namedSources = new LinkedHashMap<>();
        JSONArray sourcesArr = (JSONArray) sourcesConfig.get("sources");
        for (Object object : sourcesArr) {
            JSONObject jsonobj = (JSONObject) object;
            String id = (String) jsonobj.get("id");
            File file = new File((String) jsonobj.get("path"));

            if (namedSources.containsKey(id)) {
                throw new RuntimeException("duplicated id: " + id);
            }
            if (configurationPath == null) {
                configurationPath = file.getAbsolutePath() + File.separator + "iped";
            }

            IPEDSource source = new IPEDSource(file);
            namedSources.put(id, source);
        }

        initFromSources(namedSources);
    }

    public static void initFromSources(Map<String, IPEDSource> namedSources) {
        LOCK.writeLock().lock();
        try {
            ConcurrentHashMap<Integer, String> intToStr = new ConcurrentHashMap<>();
            ConcurrentHashMap<String, Integer> strToInt = new ConcurrentHashMap<>();
            ConcurrentHashMap<String, String> pathToId = new ConcurrentHashMap<>();

            List<IIPEDSource> sources = new ArrayList<>();
            for (Map.Entry<String, IPEDSource> entry : namedSources.entrySet()) {
                String id = entry.getKey();
                IPEDSource source = entry.getValue();
                if (id == null || id.isBlank()) {
                    throw new IllegalArgumentException("Source id cannot be null or blank");
                }
                if (strToInt.containsKey(id)) {
                    throw new RuntimeException("duplicated id: " + id);
                }
                if (source.getCaseDir() != null) {
                    pathToId.put(source.getCaseDir().toString(), id);
                }
                int idx = sources.size();
                sources.add(source);
                strToInt.put(id, idx);
                intToStr.put(idx, id);
            }

            IPEDMultiSource newMulti = new IPEDMultiSource(sources);
            sourceIntToString = intToStr;
            sourceStringToInt = strToInt;
            sourcePathToStringID = pathToId;
            multiSource = newMulti;
            GENERATION.incrementAndGet();
        } finally {
            LOCK.writeLock().unlock();
        }
    }

    public static IIPEDSource getSource(String sourceID) {
        if (sourceID == null || sourceID.isBlank()) {
            throw new NotFoundException("Source not found: " + sourceID);
        }
        LOCK.readLock().lock();
        try {
            IPEDMultiSource ms = multiSource;
            Integer id = sourceStringToInt != null ? sourceStringToInt.get(sourceID) : null;
            if (ms == null || id == null || id < 0 || id >= ms.getAtomicSources().size()) {
                throw new NotFoundException("Source not found: " + sourceID);
            }
            return ms.getAtomicSourceBySourceId(id);
        } finally {
            LOCK.readLock().unlock();
        }
    }

    public static IPEDSource getIPEDSource(String sourceID) {
        return (IPEDSource) getSource(sourceID);
    }

    public static List<String> getLoadedSourceIds() {
        LOCK.readLock().lock();
        try {
            IPEDMultiSource ms = multiSource;
            if (ms == null) {
                return Collections.emptyList();
            }
            List<String> ids = new ArrayList<>();
            for (IPEDSource src : ms.getAtomicSources()) {
                String strId = sourceIntToString.get(src.getSourceId());
                if (strId != null) {
                    ids.add(strId);
                }
            }
            return ids;
        } finally {
            LOCK.readLock().unlock();
        }
    }

    @ApiOperation(value = "List sources")
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public static DataListJSON<SourceJSON> listSources() throws TskCoreException, IOException {
        LOCK.readLock().lock();
        try {
            List<SourceJSON> data = new ArrayList<SourceJSON>();
            if (multiSource != null) {
                for (IIPEDSource source : multiSource.getAtomicSources()) {
                    int id = source.getSourceId();
                    String sourceID = sourceIntToString.get(id);
                    data.add(getone(sourceID));
                }
            }
            return new DataListJSON<SourceJSON>(data);
        } finally {
            LOCK.readLock().unlock();
        }
    }

    @ApiOperation(value = "Add source")
    @POST
    @Produces(MediaType.APPLICATION_JSON)
    public static Response addSource(@ApiParam(required = true) SourceJSON sourcejson) {
        if (sourcejson == null || sourcejson.getId() == null || sourcejson.getId().isBlank()
                || sourcejson.getPath() == null || sourcejson.getPath().isBlank()) {
            throw new BadRequestException("Both 'id' and 'path' are required");
        }
        String id = sourcejson.getId();
        String path = sourcejson.getPath();

        LOCK.writeLock().lock();
        try {
            if (sourceStringToInt.containsKey(id)) {
                throw new ClientErrorException("Duplicated source id: " + id, Response.Status.CONFLICT);
            }

            IPEDSource newSource = new IPEDSource(new File(path));
            if (multiSource == null) {
                Map<String, IPEDSource> single = new LinkedHashMap<>();
                single.put(id, newSource);
                initFromSources(single);
                return Response.ok().build();
            }

            List<IPEDSource> sources = multiSource.getAtomicSources();
            int last = sources.size();
            sources.add(newSource);
            try {
                multiSource.init();
            } catch (RuntimeException e) {
                sources.remove(last);
                throw e;
            }
            sourcePathToStringID.put(newSource.getCaseDir().toString(), id);
            sourceStringToInt.put(id, last);
            sourceIntToString.put(last, id);
            GENERATION.incrementAndGet();

            return Response.ok().build();
        } finally {
            LOCK.writeLock().unlock();
        }
    }

    @ApiOperation(value = "Get source's properties")
    @GET
    @Path("{sourceID}")
    @Produces(MediaType.APPLICATION_JSON)
    public static SourceJSON getone(@PathParam("sourceID") String sourceID) throws IOException, TskCoreException {
        SourceJSON result = new SourceJSON();
        IIPEDSource source = getSource(sourceID);
        result.setId(sourceID);
        result.setPath(source.getCaseDir().toString());
        return result;
    }

    private static JSONObject askSources(String urlToAskSources)
            throws MalformedURLException, IOException, ParseException {
        InputStream in;
        JSONObject result = new JSONObject();
        if ((new File(urlToAskSources)).exists()) {
            in = new FileInputStream(urlToAskSources);
        } else {
            URL url;
            try {
                url = URI.create(urlToAskSources).toURL();
            } catch (IllegalArgumentException e) {
                MalformedURLException ex = new MalformedURLException(
                        "Sources file not found and not a valid URL: " + urlToAskSources);
                ex.initCause(e);
                throw ex;
            }
            in = url.openConnection().getInputStream();
        }
        try {
            result = (JSONObject) JSONValue.parseWithException(new InputStreamReader(in, StandardCharsets.UTF_8));
        } finally {
            in.close();
        }
        return result;
    }
}

package iped.engine.webapi.v2;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.FieldType;
import org.apache.lucene.document.IntPoint;
import org.apache.lucene.document.LongPoint;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.SortedSetDocValuesField;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.BytesRef;
import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.http.server.NetworkListener;
import org.glassfish.jersey.grizzly2.httpserver.GrizzlyHttpServerFactory;

import com.fasterxml.jackson.databind.ObjectMapper;

import iped.engine.config.Configuration;
import iped.engine.data.IPEDSource;
import iped.engine.lucene.analysis.AnalyzerVersion;
import iped.engine.lucene.analysis.AppAnalyzer;
import iped.engine.graph.GraphTask;
import iped.engine.task.index.IndexItem;
import iped.engine.task.similarity.ImageSimilarityTask;
import iped.engine.webapi.Main;
import iped.engine.webapi.Sources;
import iped.engine.webapi.filter.ApiSecurityConfig;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;

/**
 * Self-contained synthetic test fixture creating two real Lucene 10.6.0 {@link IPEDSource} cases
 * with multi-segment indices, parent/child content docs, tree nodes, accented metadata, binary thumbnails,
 * bookmarks/selection state, and an ephemeral Grizzly HTTP server.
 */
public final class WebApiV2TestFixture implements AutoCloseable {

    public static final ObjectMapper MAPPER = new ObjectMapper();
    public static final byte[] FAKE_THUMB_A0 = createFakeBytes(2048, (byte) 0x5A);
    public static final byte[] FAKE_THUMB_A1 = createFakeBytes(4096, (byte) 0x7B);
    public static final byte[] FAKE_SIM_A0 = createFakeBytes(64, (byte) 0x3C);

    private static final String MINIMAL_CATEGORIES_JSON = """
            {
              "name": "Categories",
              "categories": [
                {
                  "name": "Documents",
                  "categories": [
                    {"name": "PDF Documents", "mimes": ["application/pdf"]},
                    {"name": "Text Documents", "mimes": ["text/plain"]}
                  ]
                },
                {"name": "Images", "mimes": ["image/jpeg"]}
              ]
            }
            """;

    private static final FieldType STORED_TOKENIZED_NO_NORMS;
    private static final FieldType DATE_FIELD_TYPE;

    static {
        STORED_TOKENIZED_NO_NORMS = new FieldType();
        STORED_TOKENIZED_NO_NORMS.setIndexOptions(IndexOptions.DOCS_AND_FREQS_AND_POSITIONS);
        STORED_TOKENIZED_NO_NORMS.setOmitNorms(true);
        STORED_TOKENIZED_NO_NORMS.setStored(true);
        STORED_TOKENIZED_NO_NORMS.freeze();

        DATE_FIELD_TYPE = new FieldType();
        DATE_FIELD_TYPE.setIndexOptions(IndexOptions.DOCS);
        DATE_FIELD_TYPE.setStored(true);
        DATE_FIELD_TYPE.setOmitNorms(true);
        DATE_FIELD_TYPE.setTokenized(false);
        DATE_FIELD_TYPE.freeze();
    }

    public final File rootDir;
    public final File caseADir;
    public final File caseBDir;
    public final IPEDSource sourceA;
    public final IPEDSource sourceB;

    private HttpServer server;
    private int port;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private WebApiV2TestFixture(File rootDir, File caseADir, File caseBDir, IPEDSource sourceA, IPEDSource sourceB) {
        this.rootDir = rootDir;
        this.caseADir = caseADir;
        this.caseBDir = caseBDir;
        this.sourceA = sourceA;
        this.sourceB = sourceB;
    }

    public static WebApiV2TestFixture create(File rootDir) throws IOException {
        File caseADir = new File(rootDir, "caseA");
        File caseBDir = new File(rootDir, "caseB");

        createCaseA(caseADir);
        createCaseB(caseBDir);

        IPEDSource srcA = new IPEDSource(caseADir);
        IPEDSource srcB = new IPEDSource(caseBDir);

        // Configure bookmarks & selection in caseA
        int bmSuspeito = srcA.getBookmarks().newBookmark("Suspeito");
        srcA.getBookmarks().addBookmark(Arrays.asList(0, 2), bmSuspeito);
        srcA.getBookmarks().setChecked(true, 0);

        // Configure bookmarks & selection in caseB
        int bmImportante = srcB.getBookmarks().newBookmark("Importante");
        srcB.getBookmarks().addBookmark(List.of(0), bmImportante);
        srcB.getBookmarks().setChecked(true, 1);

        Map<String, IPEDSource> map = new LinkedHashMap<>();
        map.put("caseA", srcA);
        map.put("caseB", srcB);
        Sources.initFromSources(map);

        return new WebApiV2TestFixture(rootDir, caseADir, caseBDir, srcA, srcB);
    }

    public void startServer(ApiSecurityConfig config) {
        stopServer();
        this.server = GrizzlyHttpServerFactory.createHttpServer(
                URI.create("http://127.0.0.1:0/"),
                Main.createResourceConfig(config));
        NetworkListener listener = this.server.getListeners().iterator().next();
        this.port = listener.getPort();
    }

    public void stopServer() {
        if (this.server != null) {
            this.server.shutdownNow();
            this.server = null;
        }
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    public HttpResponse<String> get(String path, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + path))
                .GET();
        if (headers != null) {
            headers.forEach(builder::header);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    public HttpResponse<String> postJson(String path, String jsonBody, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody != null ? jsonBody : "", StandardCharsets.UTF_8));
        if (headers != null) {
            headers.forEach(builder::header);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    public HttpResponse<String> options(String path, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + path))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody());
        if (headers != null) {
            headers.forEach(builder::header);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Override
    public void close() {
        stopServer();
        if (Sources.multiSource != null) {
            Sources.multiSource.close();
            Sources.multiSource = null;
        }
    }

    private static void prepareCaseStructure(File caseDir, boolean withNeo4j, boolean withOcrDb, boolean isReport)
            throws IOException {
        File moduleDir = new File(caseDir, IPEDSource.MODULE_DIR);
        File indexDir = new File(moduleDir, IPEDSource.INDEX_DIR);
        File dataDir = new File(moduleDir, IPEDSource.DATA_DIR);
        File libDir = new File(moduleDir, IPEDSource.LIB_DIR);
        File confDir = new File(moduleDir, "conf");

        indexDir.mkdirs();
        dataDir.mkdirs();
        libDir.mkdirs();
        confDir.mkdirs();

        new File(moduleDir, "plugins").mkdirs();
        File tskStub = new File(libDir, "tsk-stub.jar");
        Files.writeString(tskStub.toPath(), "", StandardCharsets.UTF_8);
        Files.writeString(new File(moduleDir, "LocalConfig.txt").toPath(),
                "pluginFolder = plugins\ntskJarPath = " + tskStub.getAbsolutePath().replace("\\", "/") + "\n",
                StandardCharsets.UTF_8);
        Files.writeString(new File(moduleDir, "IPEDConfig.txt").toPath(), "", StandardCharsets.UTF_8);
        Files.writeString(new File(confDir, "AnalysisConfig.txt").toPath(),
                "searchThreads = 1\npreOpenImagesOnSleuth = false\n", StandardCharsets.UTF_8);
        Files.writeString(new File(confDir, "IndexTaskConfig.txt").toPath(),
                "convertCharsToLowerCase = true\nconvertCharsToAscii = true\n", StandardCharsets.UTF_8);
        Files.writeString(new File(confDir, "CategoriesConfig.json").toPath(),
                MINIMAL_CATEGORIES_JSON, StandardCharsets.UTF_8);
        Files.writeString(new File(confDir, "TaskInstaller.xml").toPath(),
                "<tasks><task class=\"iped.engine.task.SetCategoryTask\"></task>"
                        + "<task class=\"iped.engine.task.index.IndexTask\"></task></tasks>\n",
                StandardCharsets.UTF_8);

        if (withNeo4j) {
            new File(moduleDir, GraphTask.DB_HOME_DIR).mkdirs();
        }
        if (withOcrDb) {
            File ocrFile = new File(moduleDir, "text/ocr-results.db");
            ocrFile.getParentFile().mkdirs();
            Files.writeString(ocrFile.toPath(), "stub-ocr-db", StandardCharsets.UTF_8);
        }
        if (isReport) {
            Files.writeString(new File(dataDir, "containsReport.flag").toPath(), "1", StandardCharsets.UTF_8);
        }
    }

    private static void createCaseA(File caseDir) throws IOException {
        prepareCaseStructure(caseDir, true, true, false);
        Configuration.getInstance().loadConfigurables(new File(caseDir, IPEDSource.MODULE_DIR).getAbsolutePath(), true);
        File indexDir = new File(new File(caseDir, IPEDSource.MODULE_DIR), IPEDSource.INDEX_DIR);
        IndexWriterConfig iwc = new IndexWriterConfig(AppAnalyzer.get(AnalyzerVersion.LATEST));
        try (FSDirectory dir = FSDirectory.open(indexDir.toPath()); IndexWriter writer = new IndexWriter(dir, iwc)) {
            // Segment 1
            Document parent0 = buildItemDoc(0, "Relatório_Confidencial.pdf",
                    "/Evidência/Documentos/Relatório_Confidencial.pdf", "pdf", "pdf", "application/pdf",
                    List.of("PDF Documents"), 102400L, "2024-05-10T12:00:00Z", "AAA111", "uuid-case-a",
                    FAKE_THUMB_A0, FAKE_SIM_A0, "João Silva", null);
            Document child0 = buildChildContentDoc("conteudo secreto contrato financeiro");
            writer.addDocuments(List.of(child0, parent0));

            Document parent1 = buildItemDoc(1, "Foto_Praia.jpg",
                    "/Evidência/Fotos/Foto_Praia.jpg", "jpg", "jpg", "image/jpeg",
                    List.of("Images"), 512000L, "2024-06-01T08:30:00Z", "BBB222", "uuid-case-a",
                    FAKE_THUMB_A1, null, null, List.of("-23.5505,-46.6333"));
            writer.addDocument(parent1);
            writer.commit();

            // Segment 2
            Document parent2 = buildItemDoc(2, "Notas_Reunião.txt",
                    "/Evidência/Notas_Reunião.txt", "txt", "txt", "text/plain",
                    List.of("Text Documents"), 2048L, "2024-04-01T09:15:00Z", "CCC333", "uuid-case-a",
                    null, null, "Maria José", null);
            Document child2 = buildChildContentDoc("reuniao semanal projeto secreto");
            writer.addDocuments(List.of(child2, parent2));

            // TreeNode doc (must be excluded by search)
            Document treeNode = buildItemDoc(99, "RootNode", "/RootNode", "dir", "", "application/x-directory",
                    List.of("Text Documents"), 0L, "", "", "uuid-case-a", null, null, null, null);
            treeNode.add(new StringField(BasicProps.TREENODE, "true", Field.Store.YES));
            writer.addDocument(treeNode);

            writer.setLiveCommitData(Map.of(AnalyzerVersion.COMMIT_DATA_KEY, String.valueOf(AnalyzerVersion.LATEST))
                    .entrySet());
            writer.commit();
        }
    }

    private static void createCaseB(File caseDir) throws IOException {
        prepareCaseStructure(caseDir, false, false, true);
        File indexDir = new File(new File(caseDir, IPEDSource.MODULE_DIR), IPEDSource.INDEX_DIR);
        IndexWriterConfig iwc = new IndexWriterConfig(AppAnalyzer.get(AnalyzerVersion.LATEST));
        try (FSDirectory dir = FSDirectory.open(indexDir.toPath()); IndexWriter writer = new IndexWriter(dir, iwc)) {
            Document parent0 = buildItemDoc(0, "Planilha_Pagamentos.pdf",
                    "/Backup/Planilha_Pagamentos.pdf", "pdf", "pdf", "application/pdf",
                    List.of("PDF Documents"), 307200L, "2024-07-20T18:45:00Z", "DDD444", "uuid-case-b",
                    null, null, "Carlos Eduardo", null);
            Document child0 = buildChildContentDoc("pagamento contrato secreto");
            writer.addDocuments(List.of(child0, parent0));

            Document parent1 = buildItemDoc(1, "Imagem_Recibo.jpg",
                    "/Backup/Imagem_Recibo.jpg", "jpg", "jpg", "image/jpeg",
                    List.of("Images"), 512000L, "2024-03-15T14:00:00Z", "EEE555", "uuid-case-b",
                    null, null, null, null);
            writer.addDocument(parent1);

            writer.setLiveCommitData(Map.of(AnalyzerVersion.COMMIT_DATA_KEY, String.valueOf(AnalyzerVersion.LATEST))
                    .entrySet());
            writer.commit();
        }
    }

    private static Document buildChildContentDoc(String content) {
        Document child = new Document();
        child.add(new TextField(BasicProps.CONTENT, content, Field.Store.NO));
        return child;
    }

    private static Document buildItemDoc(int id, String name, String path, String type, String ext,
            String contentType, List<String> categories, long size, String modified, String hash, String evidenceUuid,
            byte[] thumb, byte[] simFeatures, String extraAuthor, List<String> locations) {
        Document doc = new Document();

        // ID
        doc.add(new IntPoint(BasicProps.ID, id));
        doc.add(new StoredField(BasicProps.ID, id));
        doc.add(new NumericDocValuesField(BasicProps.ID, id));

        // NAME (normalized DV + original stored)
        doc.add(new Field(BasicProps.NAME, name, STORED_TOKENIZED_NO_NORMS));
        doc.add(new SortedDocValuesField(BasicProps.NAME, new BytesRef(IndexItem.normalize(name, true))));

        // PATH
        doc.add(new Field(BasicProps.PATH, path, STORED_TOKENIZED_NO_NORMS));
        doc.add(new SortedDocValuesField(BasicProps.PATH, new BytesRef(IndexItem.normalize(path, true))));

        // TYPE & EXT
        doc.add(new Field(BasicProps.TYPE, type, STORED_TOKENIZED_NO_NORMS));
        doc.add(new SortedDocValuesField(BasicProps.TYPE, new BytesRef(IndexItem.normalize(type, true))));
        doc.add(new Field(BasicProps.EXT, ext, STORED_TOKENIZED_NO_NORMS));
        doc.add(new SortedDocValuesField(BasicProps.EXT, new BytesRef(IndexItem.normalize(ext, true))));

        // CONTENTTYPE (tokenized indexed + lossless DV)
        doc.add(new Field(BasicProps.CONTENTTYPE, contentType, STORED_TOKENIZED_NO_NORMS));
        doc.add(new SortedDocValuesField(BasicProps.CONTENTTYPE, new BytesRef(contentType)));

        // CATEGORY (normalized preserve-case SortedSetDV + stored)
        for (String cat : categories) {
            doc.add(new Field(BasicProps.CATEGORY, cat, STORED_TOKENIZED_NO_NORMS));
            doc.add(new SortedSetDocValuesField(BasicProps.CATEGORY, new BytesRef(IndexItem.normalize(cat, false))));
        }

        // SIZE (BasicProps.LENGTH = "size")
        doc.add(new LongPoint(BasicProps.LENGTH, size));
        doc.add(new StoredField(BasicProps.LENGTH, size));
        doc.add(new NumericDocValuesField(BasicProps.LENGTH, size));

        // MODIFIED (date)
        doc.add(new Field(BasicProps.MODIFIED, modified, DATE_FIELD_TYPE));
        doc.add(new SortedDocValuesField(BasicProps.MODIFIED, new BytesRef(modified)));

        // HASH
        doc.add(new Field(BasicProps.HASH, hash, STORED_TOKENIZED_NO_NORMS));
        doc.add(new SortedDocValuesField(BasicProps.HASH, new BytesRef(hash)));

        // EVIDENCE_UUID
        doc.add(new StringField(BasicProps.EVIDENCE_UUID, evidenceUuid, Field.Store.YES));
        doc.add(new SortedDocValuesField(BasicProps.EVIDENCE_UUID, new BytesRef(evidenceUuid)));

        // Optional binaries (stored-only)
        if (thumb != null) {
            doc.add(new StoredField(BasicProps.THUMB, thumb));
        }
        if (simFeatures != null) {
            doc.add(new StoredField(ImageSimilarityTask.IMAGE_FEATURES, simFeatures));
        }

        // Optional extra metadata (multivalued SortedSetDV like IndexItem.addMetadataToDoc)
        if (extraAuthor != null) {
            doc.add(new Field("extraAuthor", extraAuthor, STORED_TOKENIZED_NO_NORMS));
            doc.add(new SortedSetDocValuesField("extraAuthor", new BytesRef(IndexItem.normalize(extraAuthor, true))));
        }

        // Optional geo locations (geo_ssdv_locations)
        if (locations != null) {
            for (String loc : locations) {
                doc.add(new StoredField(ExtraProperties.LOCATIONS, loc));
                doc.add(new SortedSetDocValuesField(IndexItem.GEO_SSDV_PREFIX + ExtraProperties.LOCATIONS,
                        new BytesRef(loc)));
            }
        }

        return doc;
    }

    private static byte[] createFakeBytes(int len, byte fill) {
        byte[] arr = new byte[len];
        Arrays.fill(arr, fill);
        return arr;
    }
}

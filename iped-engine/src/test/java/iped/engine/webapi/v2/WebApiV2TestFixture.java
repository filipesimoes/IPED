package iped.engine.webapi.v2;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.DoubleDocValuesField;
import org.apache.lucene.document.DoublePoint;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.FieldType;
import org.apache.lucene.document.IntPoint;
import org.apache.lucene.document.LongPoint;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.SortedNumericDocValuesField;
import org.apache.lucene.document.SortedSetDocValuesField;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.NumericUtils;
import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.http.server.NetworkListener;
import org.glassfish.jersey.grizzly2.httpserver.GrizzlyHttpServerFactory;

import com.fasterxml.jackson.databind.ObjectMapper;

import iped.engine.config.Configuration;
import iped.engine.data.IPEDSource;
import iped.engine.data.Item;
import iped.engine.graph.GraphTask;
import iped.engine.lucene.analysis.AnalyzerVersion;
import iped.engine.lucene.analysis.AppAnalyzer;
import iped.engine.preview.PreviewConstants;
import iped.engine.preview.PreviewRepository;
import iped.engine.preview.PreviewRepositoryManager;
import iped.engine.task.HashTask;
import iped.engine.task.index.IndexItem;
import iped.engine.task.regex.RegexTask;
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

    public HttpResponse<String> putJson(String path, String jsonBody, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + path))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(jsonBody != null ? jsonBody : "", StandardCharsets.UTF_8));
        if (headers != null) {
            headers.forEach(builder::header);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    public HttpResponse<String> delete(String path, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + path))
                .DELETE();
        if (headers != null) {
            headers.forEach(builder::header);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    public HttpResponse<byte[]> getBytes(String path, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + path))
                .GET();
        if (headers != null) {
            headers.forEach(builder::header);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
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
        try {
            PreviewRepositoryManager.close(new File(caseADir, IPEDSource.MODULE_DIR));
        } catch (Exception ignored) {
        }
        try {
            PreviewRepositoryManager.close(new File(caseBDir, IPEDSource.MODULE_DIR));
        } catch (Exception ignored) {
        }
        if (Sources.multiSource != null) {
            Sources.multiSource.close();
            Sources.multiSource = null;
        }
    }

    /**
     * Creates a rich two-case fixture tailored for Phase 2 tests:
     * <ul>
     *   <li>3-level hierarchy in caseA: 0 (root) -> 1 (folder) -> 2, 3 (files)</li>
     *   <li>Duplicate hash across caseA (id=2, id=4) and caseB (id=0); blank hash on caseA id=5</li>
     *   <li>References: caseA id=2 references caseB id=0 via sharedHashes, caseB id=1 via ufed:jumpTargets,
     *       and caseA id=3 via linkedItems</li>
     *   <li>Real exported text files for StandardParser extraction (caseA id=2 long text, id=3 short text)</li>
     *   <li>Previews: iped/view HTML file on caseA id=2, H2 PreviewRepository PDF on caseA id=3,
     *       and symlink escape attempt on caseA id=4</li>
     *   <li>Numeric single/multivalued double fields and regex:MONEY field for facets</li>
     * </ul>
     */
    public static WebApiV2TestFixture createPhase2(File rootDir) throws Exception {
        File caseADir = new File(rootDir, "caseA");
        File caseBDir = new File(rootDir, "caseB");

        String dupHash = "0123456789abcdef0123456789abcdef";
        String h2PreviewHash = "fedcba9876543210fedcba9876543210";
        String symlinkHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String otherHash = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

        prepareCaseStructure(caseADir, false, false, false);
        Configuration.getInstance().loadConfigurables(new File(caseADir, IPEDSource.MODULE_DIR).getAbsolutePath(),
                true);
        File moduleA = new File(caseADir, IPEDSource.MODULE_DIR);
        File exportDirA = new File(moduleA, "export");
        exportDirA.mkdirs();

        // Create real text files for StandardParser extraction
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 4000; i++) {
            longText.append(String.format("Linha %04d: relatorio forense de auditoria digital IPED.\n", i));
        }
        File exportDoc2 = new File(exportDirA, "doc2.txt");
        Files.writeString(exportDoc2.toPath(), longText.toString(), StandardCharsets.UTF_8);

        File exportDoc3 = new File(exportDirA, "doc3.txt");
        Files.writeString(exportDoc3.toPath(), "Documento curto de teste para cache LRU.", StandardCharsets.UTF_8);

        // Create iped/view preview for doc2
        Path viewDirA = moduleA.toPath().resolve(PreviewConstants.VIEW_FOLDER_NAME);
        Path viewFile2 = viewDirA.resolve("0").resolve("1").resolve(dupHash.toUpperCase() + ".html");
        Files.createDirectories(viewFile2.getParent());
        Files.writeString(viewFile2, "<html><body><div id='chat'>Preview Chat HTML</div></body></html>",
                StandardCharsets.UTF_8);

        // Create symlink pointing OUTSIDE iped/view for doc4 (must be blocked by PreviewV2Service)
        Path secretOutside = rootDir.toPath().resolve("outside-secret.html");
        Files.writeString(secretOutside, "<html>TOP SECRET OUTSIDE FILE</html>", StandardCharsets.UTF_8);
        Path symlinkView4 = viewDirA.resolve("A").resolve("A").resolve(symlinkHash.toUpperCase() + ".html");
        Files.createDirectories(symlinkView4.getParent());
        Files.createSymbolicLink(symlinkView4, secretOutside);

        // Create H2 PreviewRepository entry for doc3
        PreviewRepositoryManager.configureWritable(moduleA);
        PreviewRepository writableRepo = PreviewRepositoryManager.get(moduleA);
        Item previewStubItem = new Item();
        previewStubItem.setId(3);
        previewStubItem.setHash(h2PreviewHash);
        writableRepo.storeRawPreview(previewStubItem,
                new ByteArrayInputStream("%PDF-1.4 synthetic preview".getBytes(StandardCharsets.UTF_8)));
        PreviewRepositoryManager.close(moduleA);

        // Register double metadata types via conf/metadataTypes.txt (loaded by IPEDSource)
        Files.writeString(new File(new File(moduleA, "conf"), IndexItem.attrTypesFilename).toPath(),
                "riskScore = java.lang.Double\nmultiScores = java.lang.Double\n", StandardCharsets.UTF_8);

        String uuidA = "00000000-0000-0000-0000-00000000000a";
        String uuidB = "00000000-0000-0000-0000-00000000000b";

        File indexDirA = new File(moduleA, IPEDSource.INDEX_DIR);
        try (FSDirectory dir = FSDirectory.open(indexDirA.toPath());
                IndexWriter writer = new IndexWriter(dir,
                        new IndexWriterConfig(AppAnalyzer.get(AnalyzerVersion.LATEST)))) {

            // Doc 0: root container (no parentId)
            Document d0 = buildItemDoc(0, "EvidenceRoot", "/EvidenceRoot", "dir", "", "application/x-directory",
                    List.of("Documents"), 0L, "2024-01-01T00:00:00Z", "", uuidA, null, null, null, null);
            d0.add(new StringField(BasicProps.ISROOT, "true", Field.Store.YES));
            d0.add(new SortedDocValuesField(BasicProps.ISROOT, new BytesRef("true")));
            d0.add(new DoublePoint("riskScore", 1.5));
            d0.add(new DoubleDocValuesField("riskScore", 1.5));
            d0.add(new StoredField("riskScore", 1.5));
            writer.addDocument(d0);

            // Doc 1: child of 0
            Document d1 = buildItemDoc(1, "FolderDocs", "/EvidenceRoot/FolderDocs", "dir", "",
                    "application/x-directory", List.of("Documents"), 100L, "2024-02-01T00:00:00Z", "", uuidA,
                    null, null, null, null);
            addParentFields(d1, 0, "0");
            d1.add(new DoublePoint("riskScore", 5.5));
            d1.add(new DoubleDocValuesField("riskScore", 5.5));
            d1.add(new StoredField("riskScore", 5.5));
            writer.addDocument(d1);

            // Doc 2: child of 1, has dupHash, references doc3 (linkedItems), caseB/0 (sharedHashes), caseB/1 (ufed:jumpTargets)
            Document d2 = buildItemDoc(2, "Chat_Report.txt", "/EvidenceRoot/FolderDocs/Chat_Report.txt", "txt", "txt",
                    "text/plain", List.of("Text Documents", "Documents"), exportDoc2.length(), "2024-05-15T10:00:00Z",
                    dupHash, uuidA, null, null, "Alice", null);
            addParentFields(d2, 1, "0 1");
            d2.add(new StoredField(IndexItem.SOURCE_PATH, exportDirA.getAbsolutePath()));
            d2.add(new StoredField(IndexItem.SOURCE_DECODER, iped.utils.FileInputStreamFactory.class.getName()));
            d2.add(new StoredField(IndexItem.ID_IN_SOURCE, "doc2.txt"));
            d2.add(new StringField(IndexItem.HAS_PREVIEW, "true", Field.Store.YES));
            d2.add(new SortedDocValuesField(IndexItem.HAS_PREVIEW, new BytesRef("true")));
            d2.add(new StringField(IndexItem.PREVIEW_EXT, "html", Field.Store.YES));
            d2.add(new SortedDocValuesField(IndexItem.PREVIEW_EXT, new BytesRef("html")));
            d2.add(new Field(ExtraProperties.LINKED_ITEMS, "hash:" + h2PreviewHash, STORED_TOKENIZED_NO_NORMS));
            d2.add(new Field(ExtraProperties.SHARED_HASHES, dupHash.toUpperCase(), STORED_TOKENIZED_NO_NORMS));
            d2.add(new StringField(ExtraProperties.UFED_JUMP_TARGETS, "UFED-CaseB-Target-1", Field.Store.YES));
            d2.add(new DoublePoint("riskScore", 9.5));
            d2.add(new DoubleDocValuesField("riskScore", 9.5));
            d2.add(new StoredField("riskScore", 9.5));
            d2.add(new SortedNumericDocValuesField("multiScores", NumericUtils.doubleToSortableLong(2.5)));
            d2.add(new SortedNumericDocValuesField("multiScores", NumericUtils.doubleToSortableLong(7.5)));
            d2.add(new SortedSetDocValuesField(RegexTask.REGEX_PREFIX + "MONEY", new BytesRef("R$ 1.500,00")));
            d2.add(new SortedSetDocValuesField(RegexTask.REGEX_PREFIX + "MONEY", new BytesRef("R$ 250,00")));
            writer.addDocument(d2);

            // Doc 3: child of 1, has h2PreviewHash + H2 preview + short text
            Document d3 = buildItemDoc(3, "Contrato.pdf", "/EvidenceRoot/FolderDocs/Contrato.pdf", "pdf", "pdf",
                    "application/pdf", List.of("PDF Documents"), 20480L, "2024-06-20T12:00:00Z", h2PreviewHash,
                    uuidA, null, null, "Bob", null);
            addParentFields(d3, 1, "0 1");
            d3.add(new StoredField(IndexItem.SOURCE_PATH, exportDirA.getAbsolutePath()));
            d3.add(new StoredField(IndexItem.SOURCE_DECODER, iped.utils.FileInputStreamFactory.class.getName()));
            d3.add(new StoredField(IndexItem.ID_IN_SOURCE, "doc3.txt"));
            d3.add(new Field(HashTask.HASH.MD5.toString(), h2PreviewHash, STORED_TOKENIZED_NO_NORMS));
            d3.add(new StringField(IndexItem.HAS_PREVIEW, "true", Field.Store.YES));
            d3.add(new SortedDocValuesField(IndexItem.HAS_PREVIEW, new BytesRef("true")));
            d3.add(new StringField(IndexItem.PREVIEW_EXT, "pdf", Field.Store.YES));
            d3.add(new SortedDocValuesField(IndexItem.PREVIEW_EXT, new BytesRef("pdf")));
            d3.add(new DoublePoint("riskScore", 5.5));
            d3.add(new DoubleDocValuesField("riskScore", 5.5));
            d3.add(new StoredField("riskScore", 5.5));
            d3.add(new SortedNumericDocValuesField("multiScores", NumericUtils.doubleToSortableLong(7.5)));
            d3.add(new SortedSetDocValuesField(RegexTask.REGEX_PREFIX + "MONEY", new BytesRef("R$ 50.000,00")));
            writer.addDocument(d3);

            // Doc 4: child of 1, intra-case duplicate of doc2 (dupHash) + symlink view escape test via symlinkHash
            Document d4 = buildItemDoc(4, "Chat_Report_Copy.txt", "/EvidenceRoot/FolderDocs/Chat_Report_Copy.txt",
                    "txt", "txt", "text/plain", List.of("Text Documents"), 5000L, "2024-05-16T10:00:00Z", dupHash,
                    uuidA, null, null, "Alice", null);
            addParentFields(d4, 1, "0 1");
            writer.addDocument(d4);

            // Doc 5: symlink view escape test item (hash = symlinkHash, no real preview inside view)
            Document d5 = buildItemDoc(5, "SymlinkTest.html", "/EvidenceRoot/SymlinkTest.html", "html", "html",
                    "text/html", List.of("Documents"), 500L, "2024-07-01T10:00:00Z", symlinkHash, uuidA, null,
                    null, null, null);
            addParentFields(d5, 0, "0");
            d5.add(new StringField(IndexItem.HAS_PREVIEW, "true", Field.Store.YES));
            d5.add(new SortedDocValuesField(IndexItem.HAS_PREVIEW, new BytesRef("true")));
            d5.add(new StringField(IndexItem.PREVIEW_EXT, "html", Field.Store.YES));
            d5.add(new SortedDocValuesField(IndexItem.PREVIEW_EXT, new BytesRef("html")));
            writer.addDocument(d5);

            // Doc 6: blank hash (must never match duplicates)
            Document d6 = buildItemDoc(6, "EmptyHash.bin", "/EvidenceRoot/EmptyHash.bin", "bin", "bin",
                    "application/octet-stream", List.of("Documents"), 10L, "2024-07-02T10:00:00Z", "", uuidA,
                    null, null, null, null);
            addParentFields(d6, 0, "0");
            writer.addDocument(d6);

            writer.setLiveCommitData(
                    Map.of(AnalyzerVersion.COMMIT_DATA_KEY, String.valueOf(AnalyzerVersion.LATEST)).entrySet());
            writer.commit();
        }

        // Case B: cross-case duplicate (id=0 with dupHash) and UFED target (id=1 with ufed:id)
        prepareCaseStructure(caseBDir, false, false, false);
        File indexDirB = new File(new File(caseBDir, IPEDSource.MODULE_DIR), IPEDSource.INDEX_DIR);
        try (FSDirectory dir = FSDirectory.open(indexDirB.toPath());
                IndexWriter writer = new IndexWriter(dir,
                        new IndexWriterConfig(AppAnalyzer.get(AnalyzerVersion.LATEST)))) {

            Document b0 = buildItemDoc(0, "External_Dup.txt", "/Backup/External_Dup.txt", "txt", "txt", "text/plain",
                    List.of("Text Documents"), 5000L, "2024-08-01T00:00:00Z", dupHash, uuidB, null, null,
                    "Carlos", null);
            b0.add(new Field(HashTask.HASH.MD5.toString(), dupHash, STORED_TOKENIZED_NO_NORMS));
            writer.addDocument(b0);

            Document b1 = buildItemDoc(1, "UFED_Message.html", "/Backup/UFED_Message.html", "html", "html",
                    "text/html", List.of("Documents"), 1024L, "2024-08-02T00:00:00Z", otherHash, uuidB, null,
                    null, null, null);
            b1.add(new StringField(ExtraProperties.UFED_ID, "UFED-CaseB-Target-1", Field.Store.YES));
            writer.addDocument(b1);

            writer.setLiveCommitData(
                    Map.of(AnalyzerVersion.COMMIT_DATA_KEY, String.valueOf(AnalyzerVersion.LATEST)).entrySet());
            writer.commit();
        }

        IPEDSource srcA = new IPEDSource(caseADir);
        IPEDSource srcB = new IPEDSource(caseBDir);

        int bmSuspeito = srcA.getBookmarks().newBookmark("Suspeito");
        srcA.getBookmarks().addBookmark(Arrays.asList(2, 3), bmSuspeito);
        srcA.getBookmarks().setBookmarkComment(bmSuspeito, "Itens prioritarios");

        int bmCasoB = srcB.getBookmarks().newBookmark("ExclusivoB");
        srcB.getBookmarks().addBookmark(List.of(0), bmCasoB);

        Map<String, IPEDSource> map = new LinkedHashMap<>();
        map.put("caseA", srcA);
        map.put("caseB", srcB);
        Sources.initFromSources(map);

        return new WebApiV2TestFixture(rootDir, caseADir, caseBDir, srcA, srcB);
    }

    private static void addParentFields(Document doc, int parentId, String parentIds) {
        doc.add(new IntPoint(BasicProps.PARENTID, parentId));
        doc.add(new StoredField(BasicProps.PARENTID, parentId));
        doc.add(new NumericDocValuesField(BasicProps.PARENTID, parentId));
        doc.add(new Field(BasicProps.PARENTIDs, parentIds, STORED_TOKENIZED_NO_NORMS));
        doc.add(new SortedDocValuesField(BasicProps.PARENTIDs, new BytesRef(parentIds)));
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

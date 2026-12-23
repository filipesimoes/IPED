package iped.engine.webapi.v2;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.engine.task.similarity.ImageSimilarityTask;
import iped.engine.webapi.v2.model.HitV2JSON;
import iped.engine.webapi.v2.service.FieldProjector;
import iped.engine.webapi.v2.service.FieldProjector.ProjectionTarget;
import iped.engine.webapi.v2.service.SchemaInspector;
import iped.engine.webapi.v2.service.SchemaInspector.FieldSchemaInfo;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;

public class FieldProjectorTest {

    @ClassRule
    public static TemporaryFolder tempFolder = new TemporaryFolder();

    private static WebApiV2TestFixture fixture;
    private static Map<String, FieldSchemaInfo> schema;

    @BeforeClass
    public static void setUp() throws Exception {
        fixture = WebApiV2TestFixture.create(tempFolder.newFolder("projector-test"));
        schema = SchemaInspector.inspect(List.of(fixture.sourceA, fixture.sourceB));
    }

    @AfterClass
    public static void tearDown() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    public void testDefaultProjectionPreservesAccentsAndSkipsBinaries() throws Exception {
        int luceneId = fixture.sourceA.getLuceneId(0);
        ProjectionTarget target = new ProjectionTarget(0, "caseA", fixture.sourceA, 0, luceneId, null);

        List<HitV2JSON> hits = FieldProjector.project(List.of(target), null, false, schema);
        assertEquals(1, hits.size());

        Map<String, Object> fields = hits.get(0).getFields();
        assertEquals("Relatório_Confidencial.pdf", fields.get("name"));
        assertEquals("/Evidência/Documentos/Relatório_Confidencial.pdf", fields.get("path"));
        assertEquals("pdf", fields.get("type"));
        assertEquals(List.of("PDF Documents"), fields.get("category"));
        assertEquals(102400L, fields.get("size"));
        assertEquals("2024-05-10T12:00:00Z", fields.get("modified"));
        assertEquals("AAA111", fields.get("hash"));

        // Heavy binaries MUST NOT be loaded by default
        assertFalse(fields.containsKey(BasicProps.THUMB));
        assertFalse(fields.containsKey(ImageSimilarityTask.IMAGE_FEATURES));
        assertNull(hits.get(0).getBookmarks());
        assertNull(hits.get(0).getSelected());
    }

    @Test
    public void testDocValuesOnlyProjectionAndLengthAlias() throws Exception {
        int luceneId0 = fixture.sourceA.getLuceneId(0);
        int luceneId1 = fixture.sourceA.getLuceneId(1);
        List<ProjectionTarget> targets = List.of(
                new ProjectionTarget(0, "caseA", fixture.sourceA, 0, luceneId0, 1.5f),
                new ProjectionTarget(1, "caseA", fixture.sourceA, 1, luceneId1, 0.8f));

        // Only lossless DocValues fields (+ "length" alias -> canonical "size")
        List<String> dvOnly = List.of("length", "modified", "hash", "contentType", ExtraProperties.LOCATIONS);
        List<HitV2JSON> hits = FieldProjector.project(targets, dvOnly, true, schema);

        assertEquals(2, hits.size());
        HitV2JSON h0 = hits.get(0);
        assertEquals(102400L, h0.getFields().get("size"));
        assertFalse(h0.getFields().containsKey("length"));
        assertEquals("application/pdf", h0.getFields().get("contentType"));
        assertEquals(List.of("Suspeito"), h0.getBookmarks());
        assertEquals(Boolean.TRUE, h0.getSelected());

        HitV2JSON h1 = hits.get(1);
        assertEquals(512000L, h1.getFields().get("size"));
        assertEquals(List.of("-23.5505,-46.6333"), h1.getFields().get(ExtraProperties.LOCATIONS));
        assertEquals(Boolean.FALSE, h1.getSelected());
    }

    @Test
    public void testExplicitBinaryFieldsEncodedAsBase64() throws Exception {
        int luceneId = fixture.sourceA.getLuceneId(0);
        ProjectionTarget target = new ProjectionTarget(0, "caseA", fixture.sourceA, 0, luceneId, null);

        List<HitV2JSON> hits = FieldProjector.project(
                List.of(target),
                List.of(BasicProps.THUMB, ImageSimilarityTask.IMAGE_FEATURES, "extraAuthor"),
                false,
                schema);

        Map<String, Object> fields = hits.get(0).getFields();
        String thumbB64 = (String) fields.get(BasicProps.THUMB);
        String simB64 = (String) fields.get(ImageSimilarityTask.IMAGE_FEATURES);
        assertNotNull(thumbB64);
        assertNotNull(simB64);
        assertArrayEquals(WebApiV2TestFixture.FAKE_THUMB_A0, Base64.getDecoder().decode(thumbB64));
        assertArrayEquals(WebApiV2TestFixture.FAKE_SIM_A0, Base64.getDecoder().decode(simB64));
        assertTrue(fields.get("extraAuthor") instanceof List);
        assertEquals(List.of("João Silva"), fields.get("extraAuthor"));
    }
}

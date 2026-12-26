package iped.engine.webapi.v2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.fasterxml.jackson.databind.JsonNode;

import iped.engine.metadata.MetadataSearch;
import iped.engine.metadata.MoneyCount;
import iped.engine.metadata.RangeCount;
import iped.engine.metadata.ValueCount;
import iped.engine.search.IPEDSearcher;
import iped.engine.task.regex.RegexTask;
import iped.engine.webapi.Sources;
import iped.engine.webapi.filter.ApiSecurityConfig;
import iped.properties.BasicProps;
import iped.search.IMultiSearchResult;

public class FacetsAndMetadataDecouplingTest {

    @ClassRule
    public static TemporaryFolder tempFolder = new TemporaryFolder();

    private static WebApiV2TestFixture fixture;

    @BeforeClass
    public static void setUpClass() throws Exception {
        fixture = WebApiV2TestFixture.createPhase2(tempFolder.newFolder("facets-suite"));
        fixture.startServer(new ApiSecurityConfig(null, false, Collections.emptySet(), 1000));
    }

    @AfterClass
    public static void tearDownClass() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    public void testEngineMetadataSearchWithoutSwingApp() throws Exception {
        IPEDSearcher searcher = new IPEDSearcher(Sources.multiSource, "*");
        IMultiSearchResult result = searcher.multiSearch();

        MetadataSearch ms = new MetadataSearch(Sources.multiSource);
        ms.setIpedResult(result);

        // String multivalued field (category)
        ArrayList<ValueCount> catCounts = ms.countValues(BasicProps.CATEGORY);
        assertFalse(catCounts.isEmpty());
        boolean foundTextDocs = catCounts.stream().anyMatch(vc -> "Text Documents".equals(vc.getRawVal()) && vc.getCount() == 3);
        assertTrue("Expected Text Documents count == 3", foundTextDocs);

        // Numeric linear scale on double single-valued field (tests IEEE-754 decoding fix)
        ms.setNoRanges(false);
        ms.setLogScale(false);
        ArrayList<ValueCount> riskLinear = ms.countValues("riskScore");
        assertFalse(riskLinear.isEmpty());
        assertTrue(riskLinear.get(0) instanceof RangeCount);
        double minSeen = ((RangeCount) riskLinear.get(0)).getStart();
        double maxSeen = ((RangeCount) riskLinear.get(riskLinear.size() - 1)).getEnd();
        assertTrue("Expected finite decoded double range around [1.5, 9.5], got [" + minSeen + ", " + maxSeen + "]",
                minSeen >= 1.0 && maxSeen <= 10.0);

        // MoneyCount sorting
        ArrayList<ValueCount> moneyCounts = ms.countValues(RegexTask.REGEX_PREFIX + "MONEY");
        assertEquals(3, moneyCounts.size());
        assertTrue(moneyCounts.get(0) instanceof MoneyCount);
        List<MoneyCount> monies = new ArrayList<>();
        for (ValueCount vc : moneyCounts) {
            monies.add((MoneyCount) vc);
        }
        Collections.sort(monies);
        assertEquals(50000L, monies.get(0).getMoney());
        assertEquals(1500L, monies.get(1).getMoney());
        assertEquals(250L, monies.get(2).getMoney());
    }

    @Test
    public void testFacetsStringMultivaluedAndSorting() throws Exception {
        String body = """
                {
                  "query": "",
                  "facets": [
                    {"field": "ext", "limit": 10, "sort": "count"},
                    {"field": "category", "limit": 10, "sort": "value"},
                    {"field": "bookmarks", "limit": 10}
                  ]
                }
                """;
        HttpResponse<String> resp = fixture.postJson("/v2/facets", body, null);
        assertEquals(200, resp.statusCode());

        JsonNode root = WebApiV2TestFixture.MAPPER.readTree(resp.body());
        assertEquals(9, root.get("total").asLong());

        JsonNode extBuckets = root.get("facets").get("ext");
        assertNotNull(extBuckets);
        // txt appears on caseA/2, caseA/4, caseB/0 -> 3
        assertEquals("txt", extBuckets.get(0).get("value").asText());
        assertEquals(3, extBuckets.get(0).get("count").asLong());

        JsonNode catBuckets = root.get("facets").get("category");
        assertTrue(catBuckets.size() >= 3);
        // Sorted alphabetically by canonical value: Documents, PDF Documents, Text Documents
        assertEquals("Documents", catBuckets.get(0).get("value").asText());
        assertEquals("PDF Documents", catBuckets.get(1).get("value").asText());
        assertEquals("Text Documents", catBuckets.get(2).get("value").asText());
        assertEquals(3, catBuckets.get(2).get("count").asLong());

        JsonNode bmBuckets = root.get("facets").get("bookmarks");
        assertEquals(2, bmBuckets.size());
        assertEquals("Suspeito", bmBuckets.get(0).get("value").asText());
        assertEquals(2, bmBuckets.get(0).get("count").asLong());
    }

    @Test
    public void testFacetsNumericDiscreteAndAutoScale() throws Exception {
        String body = """
                {
                  "sources": ["caseA"],
                  "facets": [
                    {"field": "riskScore", "sort": "value"},
                    {"field": "multiScores", "sort": "value"},
                    {"field": "size", "scale": "log"}
                  ]
                }
                """;
        HttpResponse<String> resp = fixture.postJson("/v2/facets", body, null);
        assertEquals(200, resp.statusCode());

        JsonNode root = WebApiV2TestFixture.MAPPER.readTree(resp.body());
        assertEquals(7, root.get("total").asLong());

        // riskScore: 1.5 (1), 5.5 (2), 9.5 (1)
        JsonNode risk = root.get("facets").get("riskScore");
        assertEquals(3, risk.size());
        assertEquals(1.5, risk.get(0).get("value").asDouble(), 0.001);
        assertEquals(1, risk.get(0).get("count").asLong());
        assertEquals(5.5, risk.get(1).get("value").asDouble(), 0.001);
        assertEquals(2, risk.get(1).get("count").asLong());
        assertEquals(9.5, risk.get(2).get("value").asDouble(), 0.001);
        assertEquals(1, risk.get(2).get("count").asLong());

        // multiScores (SortedNumericDV): 2.5 (1), 7.5 (2)
        JsonNode multi = root.get("facets").get("multiScores");
        assertEquals(2, multi.size());
        assertEquals(2.5, multi.get(0).get("value").asDouble(), 0.001);
        assertEquals(1, multi.get(0).get("count").asLong());
        assertEquals(7.5, multi.get(1).get("value").asDouble(), 0.001);
        assertEquals(2, multi.get(1).get("count").asLong());

        // size log scale produces buckets with min & max
        JsonNode sizeLog = root.get("facets").get("size");
        assertTrue(sizeLog.size() >= 2);
        assertNotNull(sizeLog.get(0).get("min"));
        assertNotNull(sizeLog.get(0).get("max"));
    }

    @Test
    public void testFacetsExplicitRangesHalfOpenAndInclusiveOverride() throws Exception {
        // Sizes in caseA: 0, 10, 100, 500, 5000, 20480, doc2(~240KB)
        String body = """
                {
                  "sources": ["caseA"],
                  "facets": [
                    {
                      "field": "size",
                      "ranges": [
                        {"label": "small", "min": 0, "max": 5000},
                        {"label": "medium", "min": 5000, "max": 20480},
                        {"label": "large", "min": 20480}
                      ]
                    },
                    {
                      "field": "size",
                      "ranges": [
                        {"min": 0, "max": 5000, "includeMax": true}
                      ]
                    }
                  ]
                }
                """;
        // Test half-open first
        String halfOpenBody = """
                {
                  "sources": ["caseA"],
                  "facets": [
                    {
                      "field": "size",
                      "ranges": [
                        {"label": "small", "min": 0, "max": 5000},
                        {"label": "medium", "min": 5000, "max": 20480},
                        {"label": "large", "min": 20480}
                      ]
                    }
                  ]
                }
                """;
        HttpResponse<String> resp = fixture.postJson("/v2/facets", halfOpenBody, null);
        assertEquals(200, resp.statusCode());
        JsonNode buckets = WebApiV2TestFixture.MAPPER.readTree(resp.body()).get("facets").get("size");
        assertEquals(3, buckets.size());
        // [0, 5000): 0, 10, 100, 500 -> 4
        assertEquals("small", buckets.get(0).get("label").asText());
        assertEquals(4, buckets.get(0).get("count").asLong());
        // [5000, 20480): 5000 -> 1
        assertEquals("medium", buckets.get(1).get("label").asText());
        assertEquals(1, buckets.get(1).get("count").asLong());
        // [20480, *): 20480, doc2 -> 2
        assertEquals("large", buckets.get(2).get("label").asText());
        assertEquals(2, buckets.get(2).get("count").asLong());

        // Test includeMax: true override
        String inclusiveBody = """
                {
                  "sources": ["caseA"],
                  "facets": [
                    {
                      "field": "size",
                      "ranges": [
                        {"min": 0, "max": 5000, "includeMax": true}
                      ]
                    }
                  ]
                }
                """;
        HttpResponse<String> resp2 = fixture.postJson("/v2/facets", inclusiveBody, null);
        assertEquals(200, resp2.statusCode());
        JsonNode incBuckets = WebApiV2TestFixture.MAPPER.readTree(resp2.body()).get("facets").get("size");
        // [0, 5000]: 0, 10, 100, 500, 5000 -> 5
        assertEquals(5, incBuckets.get(0).get("count").asLong());
    }

    @Test
    public void testFacetsAllowedInReadOnlyMode() throws Exception {
        fixture.startServer(new ApiSecurityConfig(null, true, Collections.emptySet(), 1000));
        try {
            HttpResponse<String> resp = fixture.postJson("/v2/facets",
                    "{\"facets\":[{\"field\":\"ext\"}]}", null);
            assertEquals(200, resp.statusCode());
        } finally {
            fixture.startServer(new ApiSecurityConfig(null, false, Collections.emptySet(), 1000));
        }
    }
}

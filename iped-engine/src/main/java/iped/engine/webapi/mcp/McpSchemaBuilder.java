package iped.engine.webapi.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Fluent JSON Schema &amp; MCP tool annotation builder backed by Jackson {@link ObjectNode}.
 */
final class McpSchemaBuilder {

    private final ObjectMapper mapper;
    private final ObjectNode root;
    private final ObjectNode properties;
    private final ArrayNode required;

    private McpSchemaBuilder(ObjectMapper mapper) {
        this.mapper = mapper;
        this.root = mapper.createObjectNode();
        this.root.put("type", "object");
        this.properties = mapper.createObjectNode();
        this.root.set("properties", properties);
        this.required = mapper.createArrayNode();
    }

    static McpSchemaBuilder object(ObjectMapper mapper) {
        return new McpSchemaBuilder(mapper);
    }

    McpSchemaBuilder stringProp(String name, String description) {
        ObjectNode prop = mapper.createObjectNode();
        prop.put("type", "string");
        prop.put("description", description);
        properties.set(name, prop);
        return this;
    }

    McpSchemaBuilder enumProp(String name, String description, String... values) {
        ObjectNode prop = mapper.createObjectNode();
        prop.put("type", "string");
        prop.put("description", description);
        ArrayNode arr = mapper.createArrayNode();
        for (String v : values) {
            arr.add(v);
        }
        prop.set("enum", arr);
        properties.set(name, prop);
        return this;
    }

    McpSchemaBuilder intProp(String name, String description, Integer min, Integer max, Integer defaultVal) {
        ObjectNode prop = mapper.createObjectNode();
        prop.put("type", "integer");
        prop.put("description", description);
        if (min != null) {
            prop.put("minimum", min);
        }
        if (max != null) {
            prop.put("maximum", max);
        }
        if (defaultVal != null) {
            prop.put("default", defaultVal);
        }
        properties.set(name, prop);
        return this;
    }

    McpSchemaBuilder boolProp(String name, String description, Boolean defaultVal) {
        ObjectNode prop = mapper.createObjectNode();
        prop.put("type", "boolean");
        prop.put("description", description);
        if (defaultVal != null) {
            prop.put("default", defaultVal);
        }
        properties.set(name, prop);
        return this;
    }

    McpSchemaBuilder stringArrayProp(String name, String description) {
        ObjectNode prop = mapper.createObjectNode();
        prop.put("type", "array");
        prop.put("description", description);
        ObjectNode items = mapper.createObjectNode();
        items.put("type", "string");
        prop.set("items", items);
        properties.set(name, prop);
        return this;
    }

    McpSchemaBuilder arrayProp(String name, String description, ObjectNode itemSchema, Integer minItems,
            Integer maxItems) {
        ObjectNode prop = mapper.createObjectNode();
        prop.put("type", "array");
        prop.put("description", description);
        prop.set("items", itemSchema);
        if (minItems != null) {
            prop.put("minItems", minItems);
        }
        if (maxItems != null) {
            prop.put("maxItems", maxItems);
        }
        properties.set(name, prop);
        return this;
    }

    McpSchemaBuilder required(String... names) {
        for (String n : names) {
            required.add(n);
        }
        return this;
    }

    ObjectNode build() {
        if (!required.isEmpty()) {
            root.set("required", required);
        }
        root.put("additionalProperties", false);
        return root;
    }

    static ObjectNode annotations(ObjectMapper mapper, String title, boolean readOnly, boolean destructive,
            boolean idempotent) {
        ObjectNode ann = mapper.createObjectNode();
        ann.put("title", title);
        ann.put("readOnlyHint", readOnly);
        ann.put("destructiveHint", destructive);
        ann.put("idempotentHint", idempotent);
        ann.put("openWorldHint", false);
        return ann;
    }

    static ObjectNode searchFilterItemSchema(ObjectMapper mapper) {
        ObjectNode node = mapper.createObjectNode();
        node.put("type", "object");
        node.put("description",
                "Structured filter clause combined as BooleanClause.Occur.FILTER (supports virtual fields 'bookmarks' and 'selected')");
        ObjectNode props = mapper.createObjectNode();
        props.set("field", simpleProp(mapper, "string",
                "Field name (supports alias 'length' -> 'size', and virtual fields 'bookmarks', 'selected')"));
        ObjectNode op = simpleProp(mapper, "string", "Filter operator: eq, in, range, or exists");
        ArrayNode ops = mapper.createArrayNode();
        ops.add("eq").add("in").add("range").add("exists");
        op.set("enum", ops);
        props.set("op", op);
        props.set("value", anyDesc(mapper, "Single value for 'eq' or boolean for 'exists' (defaults to true)"));
        ObjectNode values = mapper.createObjectNode();
        values.put("type", "array");
        values.put("description", "List of values for 'in'");
        props.set("values", values);
        props.set("min", anyDesc(mapper, "Lower bound for 'range' (number or ISO-8601 date string)"));
        props.set("max", anyDesc(mapper, "Upper bound for 'range' (number or ISO-8601 date string)"));
        props.set("includeMin", simpleProp(mapper, "boolean", "Whether lower bound is inclusive (default true)"));
        props.set("includeMax", simpleProp(mapper, "boolean", "Whether upper bound is inclusive (default true)"));
        node.set("properties", props);
        ArrayNode req = mapper.createArrayNode();
        req.add("field").add("op");
        node.set("required", req);
        return node;
    }

    static ObjectNode docRefItemSchema(ObjectMapper mapper) {
        ObjectNode node = mapper.createObjectNode();
        node.put("type", "object");
        ObjectNode props = mapper.createObjectNode();
        props.set("source", simpleProp(mapper, "string", "Source case ID (from iped_get_case_stats)"));
        props.set("id", simpleProp(mapper, "integer", "IPED item ID within the source"));
        node.set("properties", props);
        ArrayNode req = mapper.createArrayNode();
        req.add("source").add("id");
        node.set("required", req);
        node.put("additionalProperties", false);
        return node;
    }

    static ObjectNode facetSpecItemSchema(ObjectMapper mapper) {
        ObjectNode rangeItem = mapper.createObjectNode();
        rangeItem.put("type", "object");
        ObjectNode rangeProps = mapper.createObjectNode();
        rangeProps.set("label", simpleProp(mapper, "string", "Optional custom bucket label"));
        rangeProps.set("min", anyDesc(mapper, "Lower bound (inclusive by default)"));
        rangeProps.set("max", anyDesc(mapper, "Upper bound (exclusive by default)"));
        rangeProps.set("includeMin", simpleProp(mapper, "boolean", "Whether lower bound is inclusive (default true)"));
        rangeProps.set("includeMax", simpleProp(mapper, "boolean", "Whether upper bound is inclusive (default false)"));
        rangeItem.set("properties", rangeProps);

        ObjectNode spec = mapper.createObjectNode();
        spec.put("type", "object");
        ObjectNode props = mapper.createObjectNode();
        props.set("field", simpleProp(mapper, "string",
                "Facetable DocValues field name (or virtual 'bookmarks' / 'selected')"));
        ObjectNode lim = simpleProp(mapper, "integer", "Maximum number of buckets to return (default 20, max 200)");
        lim.put("minimum", 1);
        lim.put("maximum", 200);
        lim.put("default", 20);
        props.set("limit", lim);
        ObjectNode sort = simpleProp(mapper, "string", "Bucket ordering: 'count' (descending) or 'value'");
        sort.set("enum", mapper.createArrayNode().add("count").add("value"));
        props.set("sort", sort);
        ObjectNode scale = simpleProp(mapper, "string", "Numeric auto-bucketing scale: 'none', 'linear', or 'log'");
        scale.set("enum", mapper.createArrayNode().add("none").add("linear").add("log"));
        props.set("scale", scale);
        ObjectNode ranges = mapper.createObjectNode();
        ranges.put("type", "array");
        ranges.put("description", "Optional explicit range buckets");
        ranges.set("items", rangeItem);
        props.set("ranges", ranges);
        spec.set("properties", props);
        spec.set("required", mapper.createArrayNode().add("field"));
        return spec;
    }

    private static ObjectNode simpleProp(ObjectMapper mapper, String type, String description) {
        ObjectNode n = mapper.createObjectNode();
        n.put("type", type);
        n.put("description", description);
        return n;
    }

    private static ObjectNode anyDesc(ObjectMapper mapper, String description) {
        ObjectNode n = mapper.createObjectNode();
        n.put("description", description);
        return n;
    }
}

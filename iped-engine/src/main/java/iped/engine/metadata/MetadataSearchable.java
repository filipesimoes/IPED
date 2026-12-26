package iped.engine.metadata;

import java.io.IOException;
import java.util.HashMap;
import java.util.Objects;
import java.util.function.Supplier;

import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.SortedNumericDocValues;
import org.apache.lucene.index.SortedSetDocValues;

import iped.data.IIPEDSource;
import iped.engine.task.index.IndexItem;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;

public class MetadataSearchable {
    protected final Supplier<IIPEDSource> sourceSupplier;

    protected volatile NumericDocValues numValues;
    protected volatile SortedNumericDocValues numValuesSet;
    protected volatile SortedDocValues docValues;
    protected volatile SortedSetDocValues docValuesSet;
    protected volatile SortedSetDocValues eventDocValuesSet;
    protected volatile HashMap<String, long[]> eventSetToOrdsCache = new HashMap<>();

    protected volatile LeafReader reader;

    protected volatile boolean isCategory = false;

    public MetadataSearchable(IIPEDSource source) {
        this(() -> source);
    }

    public MetadataSearchable(Supplier<IIPEDSource> sourceSupplier) {
        this.sourceSupplier = Objects.requireNonNull(sourceSupplier, "sourceSupplier");
    }

    public MetadataSearchable(IIPEDSource source, String field) throws IOException {
        this(() -> source, field);
    }

    public MetadataSearchable(Supplier<IIPEDSource> sourceSupplier, String field) throws IOException {
        this(sourceSupplier);
        loadDocValues(field);
    }

    protected IIPEDSource getIpedSource() {
        IIPEDSource source = sourceSupplier.get();
        if (source == null) {
            throw new IllegalStateException("IIPEDSource is not available");
        }
        return source;
    }

    protected void loadDocValues(String field) throws IOException {
        reader = getIpedSource().getLeafReader();
        numValues = reader.getNumericDocValues(field);
        numValuesSet = reader.getSortedNumericDocValues(field);
        docValues = reader.getSortedDocValues(field);
        String prefix = ExtraProperties.LOCATIONS.equals(field) ? IndexItem.GEO_SSDV_PREFIX : "";
        docValuesSet = reader.getSortedSetDocValues(prefix + field);
        if (BasicProps.TIME_EVENT.equals(field)) {
            eventDocValuesSet = reader.getSortedSetDocValues(ExtraProperties.TIME_EVENT_GROUPS);
        }
        isCategory = BasicProps.CATEGORY.equals(field);
        eventSetToOrdsCache.clear();
    }

    public boolean isSingleValuedField() {
        return numValues != null || docValues != null;
    }

    public LeafReader getReader() {
        return reader;
    }
}

package iped.engine.metadata;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.apache.commons.lang3.ArrayUtils;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.SortedSetDocValues;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.NumericUtils;

import iped.data.IIPEDSource;
import iped.data.IItemId;
import iped.engine.data.ItemId;
import iped.engine.search.MultiSearchResult;
import iped.engine.search.TimelineResults.TimeItemId;
import iped.engine.task.index.IndexItem;
import iped.engine.task.regex.RegexTask;
import iped.localization.LocalizedProperties;
import iped.properties.BasicProps;
import iped.search.IMultiSearchResult;

public class MetadataSearch extends MetadataSearchable {
    public static final String EVENT_SEPARATOR = Pattern.quote(IndexItem.EVENT_SEPARATOR);
    public static final String DEFAULT_RANGE_SEPARATOR = "to";
    public static final String MONEY_FIELD = RegexTask.REGEX_PREFIX + "MONEY";

    /*
     * LOG SCALE: Up to 40 bins: 0 -> negative infinite, 1 to 19 -> count negative
     * numbers, 20 to 37 -> count positive numbers, 38 -> positive infinite, 39 ->
     * NaN.
     */
    public static final int LOG_SCALE_BINS = 40;
    public static final int LOG_SCALE_HALF = 20;

    // LINEAR SCALE: Up to 10 bins
    public static final int LINEAR_SCALE_BINS = 10;

    protected volatile boolean logScale = false;
    protected volatile boolean noRanges = false;

    protected volatile double min, max, interval;
    protected volatile long[] actualMin, actualMax;

    protected volatile IMultiSearchResult ipedResult;

    public MetadataSearch(IIPEDSource source) {
        super(source);
    }

    public MetadataSearch(Supplier<IIPEDSource> sourceSupplier) {
        super(sourceSupplier);
    }

    protected String getRangeSeparator() {
        return DEFAULT_RANGE_SEPARATOR;
    }

    protected String getLookupErrorFallback() {
        return "[Click on Update]";
    }

    public void setIpedResult(IMultiSearchResult ipedResult2) {
        this.ipedResult = ipedResult2;
    }

    public static double decodeSingleNumeric(long raw, boolean isFloat, boolean isDouble) {
        if (isFloat) {
            return Float.intBitsToFloat((int) raw);
        } else if (isDouble) {
            return Double.longBitsToDouble(raw);
        }
        return raw;
    }

    public static double decodeSortedNumeric(long raw, boolean isFloat, boolean isDouble) {
        if (isFloat) {
            return NumericUtils.sortableIntToFloat((int) raw);
        } else if (isDouble) {
            return NumericUtils.sortableLongToDouble(raw);
        }
        return raw;
    }

    public static int computeLogBin(double val) {
        int ord = LOG_SCALE_HALF;
        if (val == Double.NEGATIVE_INFINITY) {
            return 0;
        } else if (val == Double.POSITIVE_INFINITY) {
            return LOG_SCALE_BINS - 2;
        } else if (Double.isNaN(val)) {
            return LOG_SCALE_BINS - 1;
        } else if (val < 0) {
            ord -= 1;
            double absVal = -val;
            if (absVal > 1) {
                ord = ord - (int) Math.log10(absVal);
            }
            if (ord < 1) {
                ord = 1;
            }
            return ord;
        } else if (val > 1) {
            ord = (int) Math.log10(val) + ord;
            if (ord > LOG_SCALE_BINS - 3) {
                ord = LOG_SCALE_BINS - 3;
            }
        }
        return ord;
    }

    public static double[] computeLogBinBounds(int ord) {
        double start;
        double end;
        if (ord == 0) {
            start = end = Double.NEGATIVE_INFINITY;
        } else if (ord == LOG_SCALE_BINS - 2) {
            start = end = Double.POSITIVE_INFINITY;
        } else if (ord == LOG_SCALE_BINS - 1) {
            start = end = Double.NaN;
        } else if (ord < LOG_SCALE_HALF) {
            end = ord == LOG_SCALE_HALF - 1 ? 0 : -(long) Math.pow(10, LOG_SCALE_HALF - 1 - ord);
            start = -((long) Math.pow(10, LOG_SCALE_HALF - ord) - 1);
        } else {
            start = ord == LOG_SCALE_HALF ? 0 : (long) Math.pow(10, ord - LOG_SCALE_HALF);
            end = (long) Math.pow(10, ord - LOG_SCALE_HALF + 1) - 1;
        }
        return new double[] { start, end };
    }

    public static long[][] computeIntegerLinearRanges(double min, double interval, int bins) {
        long[] rangeMin = new long[bins];
        long[] rangeMax = new long[bins];
        for (int i = 0; i < bins; i++) {
            rangeMin[i] = i == 0 ? (long) Math.floor(i * interval + min) : rangeMax[i - 1] + 1;
            rangeMax[i] = (long) Math.ceil((i + 1) * interval + min);
        }
        return new long[][] { rangeMin, rangeMax };
    }

    public static int computeLinearBin(double val, double min, double max, double interval, boolean isInteger,
            long[] rangeMin, long[] rangeMax) {
        if (val == Double.NEGATIVE_INFINITY) {
            return 0;
        }
        if (val == Double.POSITIVE_INFINITY || Double.isNaN(val)) {
            return LINEAR_SCALE_BINS - 1;
        }
        int ord = (int) ((val - min) / interval);
        if (ord >= LINEAR_SCALE_BINS) {
            ord = LINEAR_SCALE_BINS - 1;
        }
        if (isInteger && rangeMin != null && rangeMax != null) {
            long lval = (long) val;
            for (int i = Math.max(0, ord - 1); i <= ord + 1 && i < rangeMin.length; i++) {
                if (lval >= rangeMin[i] && lval <= rangeMax[i]) {
                    ord = i;
                    break;
                }
            }
        }
        if (ord < 0) {
            ord = 0;
        } else if (ord >= LINEAR_SCALE_BINS) {
            ord = LINEAR_SCALE_BINS - 1;
        }
        return ord;
    }

    public MultiSearchResult getIdsWithOrd(MultiSearchResult result, String field, Set<Integer> ordsToGet) throws IOException {
        IIPEDSource ipedSource = getIpedSource();

        boolean isNumeric = IndexItem.isNumeric(field);
        boolean isFloat = IndexItem.isFloat(field);
        boolean isDouble = IndexItem.isDouble(field);
        boolean isTimeEvent = BasicProps.TIME_EVENT.equals(field);

        // must reset docValues to call advance again
        loadDocValues(field);

        ArrayList<IItemId> items = new ArrayList<>();
        ArrayList<Float> scores = new ArrayList<>();
        int k = 0;
        if (isNumeric && numValues != null && !noRanges) {
            for (IItemId item : result.getIterator()) {
                int doc = ipedSource.getLuceneId(item);
                boolean adv = numValues.advanceExact(doc);
                if (adv) {
                    double val = decodeSingleNumeric(numValues.longValue(), isFloat, isDouble);
                    int ord;
                    if (logScale) {
                        ord = computeLogBin(val);
                    } else {
                        ord = (int) ((val - min) / interval);
                        if (val == max && min != max)
                            ord--;
                        if (!isFloat && !isDouble && actualMin != null) {
                            long lval = (long) val;
                            for (int i = Math.max(0, ord - 1); i <= ord + 1 && i < actualMin.length; i++) {
                                if (lval >= actualMin[i] && lval <= actualMax[i]) {
                                    ord = i;
                                    break;
                                }
                            }
                        }
                    }
                    if (ordsToGet.contains(ord)) {
                        items.add(item);
                        scores.add(result.getScore(k));
                    }
                }
                k++;
            }
        } else if (isNumeric && numValuesSet != null && !noRanges) {
            for (IItemId item : result.getIterator()) {
                int doc = ipedSource.getLuceneId(item);
                boolean adv = numValuesSet.advanceExact(doc);
                for (int i = 0; adv && i < numValuesSet.docValueCount(); i++) {
                    double val = decodeSortedNumeric(numValuesSet.nextValue(), isFloat, isDouble);
                    int ord;
                    if (logScale) {
                        ord = computeLogBin(val);
                    } else {
                        if (val == Double.NEGATIVE_INFINITY) {
                            ord = 0;
                        } else if (val == Double.POSITIVE_INFINITY || Double.isNaN(val)) {
                            ord = LINEAR_SCALE_BINS - 1;
                        } else {
                            ord = (int) ((val - min) / interval);
                            if (val == max && min != max)
                                ord--;
                            if (!isFloat && !isDouble && actualMin != null) {
                                long lval = (long) val;
                                for (int j = Math.max(0, ord - 1); j <= ord + 1 && j < actualMin.length; j++) {
                                    if (lval >= actualMin[j] && lval <= actualMax[j]) {
                                        ord = j;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                    if (ordsToGet.contains(ord)) {
                        items.add(item);
                        scores.add(result.getScore(k));
                        break;
                    }
                }
                k++;
            }
        } else if (isNumeric && numValuesSet != null && noRanges) {
            Set<Double> set = new HashSet<>();
            for (IItemId item : result.getIterator()) {
                int doc = ipedSource.getLuceneId(item);
                boolean adv = numValuesSet.advanceExact(doc);
                for (int i = 0; adv && i < numValuesSet.docValueCount(); i++) {
                    double val = decodeSortedNumeric(numValuesSet.nextValue(), isFloat, isDouble);
                    set.add(val);
                }
            }
            ArrayList<Double> l = new ArrayList<>(set);
            Collections.sort(l);
            set.clear();
            for (int ord : ordsToGet) {
                if (ord >= 0 && ord < l.size())
                    set.add(l.get(ord));
            }
            if (!set.isEmpty()) {
                // must reset docValues to call advance again
                loadDocValues(field);
                for (IItemId item : result.getIterator()) {
                    int doc = ipedSource.getLuceneId(item);
                    boolean adv = numValuesSet.advanceExact(doc);
                    for (int i = 0; adv && i < numValuesSet.docValueCount(); i++) {
                        double val = decodeSortedNumeric(numValuesSet.nextValue(), isFloat, isDouble);
                        if (set.contains(val)) {
                            items.add(item);
                            scores.add(result.getScore(k));
                            break;
                        }
                    }
                    k++;
                }
            }
        } else if (isNumeric && numValues != null && noRanges) {
            Set<Double> set = new HashSet<>();
            for (IItemId item : result.getIterator()) {
                int doc = ipedSource.getLuceneId(item);
                boolean adv = numValues.advanceExact(doc);
                if (adv) {
                    double val = decodeSingleNumeric(numValues.longValue(), isFloat, isDouble);
                    set.add(val);
                }
            }
            ArrayList<Double> l = new ArrayList<>(set);
            Collections.sort(l);
            set.clear();
            for (int ord : ordsToGet) {
                if (ord >= 0 && ord < l.size())
                    set.add(l.get(ord));
            }
            if (!set.isEmpty()) {
                // must reset docValues to call advance again
                loadDocValues(field);
                for (IItemId item : result.getIterator()) {
                    int doc = ipedSource.getLuceneId(item);
                    boolean adv = numValues.advanceExact(doc);
                    if (adv) {
                        double val = decodeSingleNumeric(numValues.longValue(), isFloat, isDouble);
                        if (set.contains(val)) {
                            items.add(item);
                            scores.add(result.getScore(k));
                        }
                    }
                    k++;
                }
            }
        } else if (docValues != null) {
            for (IItemId item : result.getIterator()) {
                int doc = ipedSource.getLuceneId(item);
                boolean adv = docValues.advanceExact(doc);
                if (adv && ordsToGet.contains(docValues.ordValue())) {
                    items.add(item);
                    scores.add(result.getScore(k));
                }
                k++;
            }
        } else if (docValuesSet != null) {
            for (IItemId item : result.getIterator()) {
                if (isTimeEvent && item instanceof TimeItemId) {
                    TimeItemId timeId = (TimeItemId) item;
                    String eventSet = timeId.getTimeEventValue(eventDocValuesSet);
                    long[] ords = getEventOrdsFromEventSet(docValuesSet, eventSet);
                    for (long ord : ords) {
                        if (ordsToGet.contains((int) ord)) {
                            items.add(item);
                            scores.add(result.getScore(k));
                            break;
                        }
                    }
                } else {
                    int doc = ipedSource.getLuceneId(item);
                    boolean adv = docValuesSet.advanceExact(doc);
                    long ord;
                    for (int ordIdx = 0, ordCnt = adv ? docValuesSet.docValueCount() : 0; ordIdx < ordCnt; ordIdx++) {
                        ord = docValuesSet.nextOrd();
                        if (ordsToGet.contains((int) ord)) {
                            items.add(item);
                            scores.add(result.getScore(k));
                            break;
                        }
                    }
                }
                k++;
            }
        }

        return new MultiSearchResult(items.toArray(new ItemId[0]), ArrayUtils.toPrimitive(scores.toArray(new Float[0])));
    }

    private long[] getEventOrdsFromEventSet(SortedSetDocValues eventDocValues, String eventSet) throws IOException {
        long[] ords = eventSetToOrdsCache.get(eventSet);
        if (ords != null) {
            return ords;
        }
        String[] events = eventSet.split(EVENT_SEPARATOR);
        ords = new long[events.length];
        for (int i = 0; i < ords.length; i++) {
            long ord = eventDocValues.lookupTerm(new BytesRef(events[i]));
            ords[i] = ord;
        }
        eventSetToOrdsCache.put(eventSet, ords);
        return ords;
    }

    public ArrayList<ValueCount> countValues(String field) throws IOException {
        IIPEDSource ipedSource = getIpedSource();
        reader = ipedSource.getLeafReader();

        field = LocalizedProperties.getNonLocalizedField(field.trim());

        loadDocValues(field);

        boolean isNumeric = IndexItem.isNumeric(field);
        boolean isFloat = IndexItem.isFloat(field);
        boolean isDouble = IndexItem.isDouble(field);
        boolean isTimeEvent = BasicProps.TIME_EVENT.equals(field);

        int[] valueCount = null;
        min = Double.MAX_VALUE;
        max = -Double.MAX_VALUE;
        interval = 0;

        actualMin = null;
        actualMax = null;
        ArrayList<ValueCount> list = new ArrayList<>();

        // Used for linearScale
        boolean hasNegativeInfinite = false;
        boolean hasPositiveInfinite = false;
        boolean hasNaN = false;

        if (isNumeric && numValues != null && !noRanges) {
            if (logScale) {
                valueCount = new int[LOG_SCALE_BINS];
                for (IItemId item : ipedResult.getIterator()) {
                    int doc = ipedSource.getLuceneId(item);
                    boolean adv = numValues.advanceExact(doc);
                    if (adv) {
                        double val = decodeSingleNumeric(numValues.longValue(), isFloat, isDouble);
                        int ord = computeLogBin(val);
                        valueCount[ord]++;
                    }
                }
            } else {
                for (IItemId item : ipedResult.getIterator()) {
                    int doc = ipedSource.getLuceneId(item);
                    boolean adv = numValues.advanceExact(doc);
                    if (adv) {
                        double val = decodeSingleNumeric(numValues.longValue(), isFloat, isDouble);
                        if (Double.isFinite(val)) {
                            if (val < min)
                                min = val;
                            if (val > max)
                                max = val;
                        }
                    }
                }
                valueCount = new int[LINEAR_SCALE_BINS];
                interval = min >= max ? 1 : (max - min) / LINEAR_SCALE_BINS;
                long[] rangeMin = null;
                long[] rangeMax = null;
                if (!isFloat && !isDouble) {
                    long[][] ranges = computeIntegerLinearRanges(min, interval, valueCount.length);
                    rangeMin = ranges[0];
                    rangeMax = ranges[1];
                    actualMin = new long[valueCount.length];
                    actualMax = new long[valueCount.length];
                    Arrays.fill(actualMin, Long.MAX_VALUE);
                    Arrays.fill(actualMax, Long.MIN_VALUE);
                }
                // must reset docValues to call advance again
                loadDocValues(field);
                for (IItemId item : ipedResult.getIterator()) {
                    int doc = ipedSource.getLuceneId(item);
                    boolean adv = numValues.advanceExact(doc);
                    if (adv) {
                        double val = decodeSingleNumeric(numValues.longValue(), isFloat, isDouble);
                        if (val == Double.NEGATIVE_INFINITY) {
                            hasNegativeInfinite = true;
                        } else if (val == Double.POSITIVE_INFINITY) {
                            hasPositiveInfinite = true;
                        } else if (Double.isNaN(val)) {
                            hasNaN = true;
                        }
                        int ord = computeLinearBin(val, min, max, interval, !isFloat && !isDouble, rangeMin, rangeMax);
                        if (!isFloat && !isDouble) {
                            long lval = (long) val;
                            if (lval < actualMin[ord])
                                actualMin[ord] = lval;
                            if (lval > actualMax[ord])
                                actualMax[ord] = lval;
                        }
                        valueCount[ord]++;
                    }
                }
            }
        } else if (isNumeric && numValuesSet != null && !noRanges) {
            if (logScale) {
                valueCount = new int[LOG_SCALE_BINS];
                for (IItemId item : ipedResult.getIterator()) {
                    int doc = ipedSource.getLuceneId(item);
                    boolean adv = numValuesSet.advanceExact(doc);
                    int prevOrd = -1;
                    for (int i = 0; adv && i < numValuesSet.docValueCount(); i++) {
                        double val = decodeSortedNumeric(numValuesSet.nextValue(), isFloat, isDouble);
                        int ord = computeLogBin(val);
                        if (ord != prevOrd)
                            valueCount[ord]++;
                        prevOrd = ord;
                    }
                }
            } else {
                for (IItemId item : ipedResult.getIterator()) {
                    int doc = ipedSource.getLuceneId(item);
                    boolean adv = numValuesSet.advanceExact(doc);
                    for (int i = 0; adv && i < numValuesSet.docValueCount(); i++) {
                        double val = decodeSortedNumeric(numValuesSet.nextValue(), isFloat, isDouble);
                        if (Double.isFinite(val)) {
                            if (val < min)
                                min = val;
                            if (val > max)
                                max = val;
                        }
                    }
                }
                valueCount = new int[LINEAR_SCALE_BINS];
                interval = min >= max ? 1 : (max - min) / LINEAR_SCALE_BINS;
                long[] rangeMin = null;
                long[] rangeMax = null;
                if (!isFloat && !isDouble) {
                    long[][] ranges = computeIntegerLinearRanges(min, interval, valueCount.length);
                    rangeMin = ranges[0];
                    rangeMax = ranges[1];
                    actualMin = new long[valueCount.length];
                    actualMax = new long[valueCount.length];
                    Arrays.fill(actualMin, Long.MAX_VALUE);
                    Arrays.fill(actualMax, Long.MIN_VALUE);
                }
                // must reset docValues to call advance again
                loadDocValues(field);
                for (IItemId item : ipedResult.getIterator()) {
                    int doc = ipedSource.getLuceneId(item);
                    boolean adv = numValuesSet.advanceExact(doc);
                    int prevOrd = -1;
                    for (int i = 0; adv && i < numValuesSet.docValueCount(); i++) {
                        double val = decodeSortedNumeric(numValuesSet.nextValue(), isFloat, isDouble);
                        if (val == Double.NEGATIVE_INFINITY) {
                            hasNegativeInfinite = true;
                        } else if (val == Double.POSITIVE_INFINITY) {
                            hasPositiveInfinite = true;
                        } else if (Double.isNaN(val)) {
                            hasNaN = true;
                        }
                        int ord = computeLinearBin(val, min, max, interval, !isFloat && !isDouble, rangeMin, rangeMax);
                        if (!isFloat && !isDouble) {
                            long lval = (long) val;
                            if (lval < actualMin[ord])
                                actualMin[ord] = lval;
                            if (lval > actualMax[ord])
                                actualMax[ord] = lval;
                        }
                        if (ord != prevOrd)
                            valueCount[ord]++;
                        prevOrd = ord;
                    }
                }
            }
        } else if (isNumeric && numValuesSet != null && noRanges) {
            HashMap<Double, SingleValueCount> map = new HashMap<>();
            for (IItemId item : ipedResult.getIterator()) {
                int doc = ipedSource.getLuceneId(item);
                boolean adv = numValuesSet.advanceExact(doc);
                for (int i = 0; adv && i < numValuesSet.docValueCount(); i++) {
                    double val = decodeSortedNumeric(numValuesSet.nextValue(), isFloat, isDouble);
                    SingleValueCount v = map.get(val);
                    if (v == null)
                        map.put(val, v = new SingleValueCount(val));
                    v.incrementCount();
                }
            }
            ArrayList<SingleValueCount> l = new ArrayList<>(map.values());
            Collections.sort(l);
            for (int i = 0; i < l.size(); i++) {
                l.get(i).setOrd(i);
            }
            list.addAll(l);
        } else if (isNumeric && numValues != null && noRanges) {
            HashMap<Double, SingleValueCount> map = new HashMap<>();
            for (IItemId item : ipedResult.getIterator()) {
                int doc = ipedSource.getLuceneId(item);
                boolean adv = numValues.advanceExact(doc);
                if (adv) {
                    double val = decodeSingleNumeric(numValues.longValue(), isFloat, isDouble);
                    SingleValueCount v = map.get(val);
                    if (v == null)
                        map.put(val, v = new SingleValueCount(val));
                    v.incrementCount();
                }
            }
            ArrayList<SingleValueCount> l = new ArrayList<>(map.values());
            Collections.sort(l);
            for (int i = 0; i < l.size(); i++) {
                l.get(i).setOrd(i);
            }
            list.addAll(l);
        } else if (docValues != null) {
            valueCount = new int[docValues.getValueCount()];
            for (IItemId item : ipedResult.getIterator()) {
                int doc = ipedSource.getLuceneId(item);
                boolean adv = docValues.advanceExact(doc);
                if (adv) {
                    int ord = docValues.ordValue();
                    valueCount[ord]++;
                }
            }
        } else if (docValuesSet != null) {
            valueCount = new int[(int) docValuesSet.getValueCount()];
            for (IItemId item : ipedResult.getIterator()) {
                if (isTimeEvent && item instanceof TimeItemId) {
                    TimeItemId timeId = (TimeItemId) item;
                    String eventSet = timeId.getTimeEventValue(eventDocValuesSet);
                    long[] ords = getEventOrdsFromEventSet(docValuesSet, eventSet);
                    for (long ord : ords) {
                        valueCount[(int) ord]++;
                    }
                } else {
                    int doc = ipedSource.getLuceneId(item);
                    boolean adv = docValuesSet.advanceExact(doc);
                    long ord, prevOrd = -1;
                    for (int ordIdx = 0, ordCnt = adv ? docValuesSet.docValueCount() : 0; ordIdx < ordCnt; ordIdx++) {
                        ord = docValuesSet.nextOrd();
                        if (prevOrd != ord)
                            valueCount[(int) ord]++;
                        prevOrd = ord;
                    }
                }
            }
        }
        if (isNumeric && !noRanges && valueCount != null) {
            String rangeSep = getRangeSeparator();
            for (int ord = 0; ord < valueCount.length; ord++) {
                if (valueCount[ord] > 0) {
                    double start;
                    double end;
                    if (logScale) {
                        double[] bounds = computeLogBinBounds(ord);
                        start = bounds[0];
                        end = bounds[1];
                    } else {
                        if (actualMin != null) {
                            start = actualMin[ord];
                            end = actualMax[ord];
                        } else {
                            start = min + ord * interval;
                            end = min + (ord + 1) * interval;
                            if (ord == 0 && hasNegativeInfinite) {
                                start = Double.NEGATIVE_INFINITY;
                                if (min >= max)
                                    end = start;
                            } else if (ord == LINEAR_SCALE_BINS - 1 && hasNaN) {
                                end = Double.NaN;
                                if (min >= max)
                                    start = end;
                            } else if (ord == LINEAR_SCALE_BINS - 1 && hasPositiveInfinite) {
                                end = Double.POSITIVE_INFINITY;
                                if (min >= max)
                                    start = end;
                            }
                        }
                    }
                    list.add(new RangeCount(start, end, ord, valueCount[ord], rangeSep));
                }
            }
        } else if (docValues != null && (!isNumeric || !noRanges)) {
            LookupOrd lo = new LookupOrdSDV(docValues);
            lo.setErrorFallback(getLookupErrorFallback());
            for (int ord = 0; ord < valueCount.length; ord++)
                if (valueCount[ord] > 0)
                    list.add(new ValueCount(lo, ord, valueCount[ord]));
        } else if (docValuesSet != null && (!isNumeric || !noRanges)) {
            LookupOrd lo = new LookupOrdSSDV(docValuesSet);
            lo.setCategory(BasicProps.CATEGORY.equals(field));
            lo.setErrorFallback(getLookupErrorFallback());
            boolean isMoney = field.equals(MONEY_FIELD);
            for (int ord = 0; ord < valueCount.length; ord++)
                if (valueCount[ord] > 0)
                    if (!isMoney)
                        list.add(new ValueCount(lo, ord, valueCount[ord]));
                    else
                        list.add(new MoneyCount(lo, ord, valueCount[ord]));
        }

        return list;
    }

    public boolean isCategory() {
        return isCategory;
    }

    public SortedSetDocValues getDocValuesSet() {
        return docValuesSet;
    }

    public void setLogScale(boolean b) {
        logScale = b;
    }

    public void setNoRanges(boolean b) {
        noRanges = b;
    }

    public static class LookupOrdSDV extends LookupOrd {

        private final SortedDocValues sdv;

        public LookupOrdSDV(SortedDocValues sdv) {
            this.sdv = sdv;
        }

        @Override
        public String lookupOrd(int ord) throws IOException {
            BytesRef ref;
            synchronized (sdv) {
                ref = sdv.lookupOrd(ord);
            }
            return ref.utf8ToString();
        }
    }

    public static class LookupOrdSSDV extends LookupOrd {

        private final SortedSetDocValues ssdv;

        public LookupOrdSSDV(SortedSetDocValues ssdv) {
            this.ssdv = ssdv;
        }

        @Override
        public String lookupOrd(int ord) throws IOException {
            BytesRef ref;
            synchronized (ssdv) {
                ref = ssdv.lookupOrd(ord);
            }
            return ref.utf8ToString();
        }
    }
}

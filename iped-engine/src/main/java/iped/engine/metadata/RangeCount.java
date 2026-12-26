package iped.engine.metadata;

import java.text.NumberFormat;

import iped.utils.LocalizedFormat;

public class RangeCount extends ValueCount {
    protected double start, end;
    protected final String rangeSeparator;

    public RangeCount(double start, double end, int ord, int count) {
        this(start, end, ord, count, MetadataSearch.DEFAULT_RANGE_SEPARATOR);
    }

    public RangeCount(double start, double end, int ord, int count, String rangeSeparator) {
        super(null, ord, count);
        this.start = start;
        this.end = end;
        this.rangeSeparator = rangeSeparator != null ? rangeSeparator : MetadataSearch.DEFAULT_RANGE_SEPARATOR;
    }

    @Override
    public String toString() {
        NumberFormat nf = LocalizedFormat.getNumberInstance();
        StringBuilder sb = new StringBuilder();
        sb.append(getVal());
        sb.append(" (");
        sb.append(nf.format(count));
        sb.append(')');
        return sb.toString();
    }

    @Override
    public String getVal() {
        StringBuilder sb = new StringBuilder();
        NumberFormat nf = LocalizedFormat.getNumberInstance();
        sb.append(nf.format(start));
        if (start != end && (!Double.isNaN(start) || !Double.isNaN(end))) {
            sb.append(' ');
            sb.append(rangeSeparator);
            sb.append(' ');
            sb.append(nf.format(end));
        }
        return sb.toString();
    }

    public double getStart() {
        return start;
    }

    public double getEnd() {
        return end;
    }

    @Override
    public boolean equals(Object obj) {
        if (obj instanceof RangeCount) {
            RangeCount rc = (RangeCount) obj;
            if (this.start == rc.start && this.end == rc.end) {
                return true;
            }
        }
        return false;
    }

    @Override
    public int hashCode() {
        return Double.hashCode(start);
    }
}

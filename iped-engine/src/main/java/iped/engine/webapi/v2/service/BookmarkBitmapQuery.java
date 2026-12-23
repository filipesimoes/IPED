package iped.engine.webapi.v2.service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.search.ConstantScoreScorer;
import org.apache.lucene.search.ConstantScoreWeight;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.QueryVisitor;
import org.apache.lucene.search.ScoreMode;
import org.apache.lucene.search.ScorerSupplier;
import org.apache.lucene.search.Weight;
import org.apache.lucene.util.BitSetIterator;
import org.apache.lucene.util.FixedBitSet;

import iped.data.IBookmarks;
import iped.data.IIPEDSource;
import iped.engine.data.IPEDMultiSource;
import iped.engine.data.IPEDSource;
import iped.properties.BasicProps;

/**
 * Filter-only Lucene {@link Query} backed by IPED's {@link IBookmarks} ({@code RoaringBitmap}).
 * Supports virtual filters on {@code bookmarks} ({@code eq}, {@code in}, {@code exists}) and
 * {@code selected} ({@code eq}: {@code true}/{@code false}), working seamlessly on both single-case
 * {@link IPEDSource} and multi-case {@link IPEDMultiSource} readers.
 */
public final class BookmarkBitmapQuery extends Query {

    public enum Mode {
        BOOKMARKS_IN,
        BOOKMARKS_EXISTS,
        SELECTED
    }

    private final IIPEDSource targetCase;
    private final Mode mode;
    private final Set<String> bookmarkNames;
    private final boolean expectedBoolean;

    private BookmarkBitmapQuery(IIPEDSource targetCase, Mode mode, Set<String> bookmarkNames, boolean expectedBoolean) {
        this.targetCase = Objects.requireNonNull(targetCase, "targetCase");
        this.mode = Objects.requireNonNull(mode, "mode");
        this.bookmarkNames = bookmarkNames != null ? Collections.unmodifiableSet(new LinkedHashSet<>(bookmarkNames))
                : Collections.emptySet();
        this.expectedBoolean = expectedBoolean;
    }

    public static BookmarkBitmapQuery forBookmarks(IIPEDSource targetCase, Set<String> bookmarkNames) {
        return new BookmarkBitmapQuery(targetCase, Mode.BOOKMARKS_IN, bookmarkNames, true);
    }

    public static BookmarkBitmapQuery forBookmarksExists(IIPEDSource targetCase, boolean exists) {
        return new BookmarkBitmapQuery(targetCase, Mode.BOOKMARKS_EXISTS, Collections.emptySet(), exists);
    }

    public static BookmarkBitmapQuery forSelected(IIPEDSource targetCase, boolean selected) {
        return new BookmarkBitmapQuery(targetCase, Mode.SELECTED, Collections.emptySet(), selected);
    }

    @Override
    public Weight createWeight(IndexSearcher searcher, ScoreMode scoreMode, float boost) throws IOException {
        return new ConstantScoreWeight(this, boost) {

            @Override
            public boolean isCacheable(LeafReaderContext ctx) {
                // Bookmarks and selection can be mutated dynamically without reopening the IndexReader.
                return false;
            }

            @Override
            public ScorerSupplier scorerSupplier(LeafReaderContext context) throws IOException {
                FixedBitSet matches = buildLeafBitSet(context);
                int cardinality = matches != null ? matches.cardinality() : 0;
                if (cardinality == 0) {
                    return null;
                }
                return new ScorerSupplier() {
                    @Override
                    public org.apache.lucene.search.Scorer get(long leadCost) {
                        return new ConstantScoreScorer(score(), scoreMode, new BitSetIterator(matches, cardinality));
                    }

                    @Override
                    public long cost() {
                        return cardinality;
                    }
                };
            }

            @Override
            public int count(LeafReaderContext context) throws IOException {
                if (context.reader().hasDeletions()) {
                    return -1;
                }
                FixedBitSet matches = buildLeafBitSet(context);
                return matches != null ? matches.cardinality() : 0;
            }
        };
    }

    private FixedBitSet buildLeafBitSet(LeafReaderContext context) throws IOException {
        IPEDSource atomicSource = resolveAtomicSource(context);
        if (atomicSource == null) {
            return null;
        }
        IBookmarks bm = atomicSource.getBookmarks();
        LeafReader reader = context.reader();
        NumericDocValues idDv = reader.getNumericDocValues(BasicProps.ID);
        if (idDv == null) {
            return null;
        }

        int maxDoc = reader.maxDoc();
        FixedBitSet bitSet = new FixedBitSet(maxDoc);

        if (bm == null) {
            // If no bookmarks state exists, only negated filters (exists=false / selected=false) can match.
            if ((mode == Mode.BOOKMARKS_EXISTS || mode == Mode.SELECTED) && !expectedBoolean) {
                int doc;
                while ((doc = idDv.nextDoc()) != DocIdSetIterator.NO_MORE_DOCS) {
                    bitSet.set(doc);
                }
                return bitSet;
            }
            return null;
        }

        switch (mode) {
            case SELECTED -> {
                int doc;
                while ((doc = idDv.nextDoc()) != DocIdSetIterator.NO_MORE_DOCS) {
                    int itemId = (int) idDv.longValue();
                    if (bm.isChecked(itemId) == expectedBoolean) {
                        bitSet.set(doc);
                    }
                }
            }
            case BOOKMARKS_EXISTS -> {
                int doc;
                while ((doc = idDv.nextDoc()) != DocIdSetIterator.NO_MORE_DOCS) {
                    int itemId = (int) idDv.longValue();
                    if (bm.hasBookmark(itemId) == expectedBoolean) {
                        bitSet.set(doc);
                    }
                }
            }
            case BOOKMARKS_IN -> {
                List<Integer> resolvedIds = new ArrayList<>();
                for (String name : bookmarkNames) {
                    int bmId = bm.getBookmarkId(name);
                    if (bmId != -1) {
                        resolvedIds.add(bmId);
                    }
                }
                if (resolvedIds.isEmpty()) {
                    return null;
                }
                int[] bmIdArray = resolvedIds.stream().mapToInt(Integer::intValue).toArray();
                int doc;
                while ((doc = idDv.nextDoc()) != DocIdSetIterator.NO_MORE_DOCS) {
                    int itemId = (int) idDv.longValue();
                    for (int bmId : bmIdArray) {
                        if (bm.hasBookmark(itemId, bmId)) {
                            bitSet.set(doc);
                            break;
                        }
                    }
                }
            }
        }
        return bitSet;
    }

    private IPEDSource resolveAtomicSource(LeafReaderContext context) {
        if (targetCase instanceof IPEDMultiSource multi) {
            IIPEDSource atomic = multi.getAtomicSource(context.docBase);
            return atomic instanceof IPEDSource s ? s : null;
        }
        return targetCase instanceof IPEDSource s ? s : null;
    }

    @Override
    public void visit(QueryVisitor visitor) {
        visitor.visitLeaf(this);
    }

    @Override
    public String toString(String field) {
        return "BookmarkBitmapQuery(" + mode + ", names=" + bookmarkNames + ", expected=" + expectedBoolean + ")";
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof BookmarkBitmapQuery other)) {
            return false;
        }
        return targetCase == other.targetCase
                && mode == other.mode
                && expectedBoolean == other.expectedBoolean
                && Objects.equals(bookmarkNames, other.bookmarkNames);
    }

    @Override
    public int hashCode() {
        return Objects.hash(System.identityHashCode(targetCase), mode, bookmarkNames, expectedBoolean);
    }
}

package iped.engine.webapi.v2.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import iped.engine.data.Category;
import iped.engine.data.IPEDSource;
import iped.engine.localization.CategoryLocalization;
import iped.engine.webapi.Sources;
import iped.engine.webapi.v2.model.CategoryNodeJSON;

/**
 * Shared service for reading hierarchical category trees with optional pruning of empty branches.
 */
public final class CategoriesV2Service {

    private CategoriesV2Service() {
    }

    public static CategoryNodeJSON getTree(String sourceID, boolean nonEmptyOnly) {
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            IPEDSource target;
            if (sourceID != null && !sourceID.isBlank()) {
                target = Sources.getIPEDSource(sourceID);
            } else {
                target = Sources.multiSource;
            }
            if (target == null || target.getCategoryTree() == null) {
                return new CategoryNodeJSON("Categories", "Categories", 0L, Collections.emptyList());
            }
            return toNodeJSON(target.getCategoryTree(), nonEmptyOnly, true);
        } finally {
            readLock.unlock();
        }
    }

    public static CategoryNodeJSON toNodeJSON(Category cat, boolean nonEmptyOnly) {
        return toNodeJSON(cat, nonEmptyOnly, true);
    }

    private static CategoryNodeJSON toNodeJSON(Category cat, boolean nonEmptyOnly, boolean isRoot) {
        String name = cat.getName();
        String localized = CategoryLocalization.getInstance().getLocalizedCategory(name);
        List<CategoryNodeJSON> children = new ArrayList<>();
        if (cat.getChildren() != null) {
            for (Category child : cat.getChildren()) {
                CategoryNodeJSON childNode = toNodeJSON(child, nonEmptyOnly, false);
                if (childNode != null) {
                    children.add(childNode);
                }
            }
        }
        long count = cat.getNumItems() >= 0 ? cat.getNumItems() : 0L;
        if (nonEmptyOnly && !isRoot && count == 0L && children.isEmpty()) {
            return null;
        }
        return new CategoryNodeJSON(name, localized, count, children);
    }
}

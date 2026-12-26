package iped.app.metadata;

import iped.app.ui.App;
import iped.app.ui.Messages;

public class MetadataSearch extends iped.engine.metadata.MetadataSearch {
    public static final String RANGE_SEPARATOR = Messages.getString("MetadataPanel.RangeSeparator"); //$NON-NLS-1$

    public MetadataSearch() {
        super(() -> App.get().appCase);
    }

    @Override
    protected String getRangeSeparator() {
        return RANGE_SEPARATOR;
    }

    @Override
    protected String getLookupErrorFallback() {
        return Messages.getString("MetadataPanel.UpdateWarn"); //$NON-NLS-1$
    }
}

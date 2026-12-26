package iped.engine.metadata;

import java.io.IOException;

public abstract class LookupOrd {
    protected boolean isCategory = false;
    protected String errorFallback = "[Click on Update]";

    public abstract String lookupOrd(int ord) throws IOException;

    public boolean isCategory() {
        return isCategory;
    }

    public void setCategory(boolean isCategory) {
        this.isCategory = isCategory;
    }

    public String getErrorFallback() {
        return errorFallback;
    }

    public void setErrorFallback(String errorFallback) {
        if (errorFallback != null) {
            this.errorFallback = errorFallback;
        }
    }
}

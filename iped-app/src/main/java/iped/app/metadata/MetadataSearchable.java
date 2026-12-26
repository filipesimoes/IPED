package iped.app.metadata;

import java.io.IOException;

import iped.app.ui.App;

public class MetadataSearchable extends iped.engine.metadata.MetadataSearchable {

    public MetadataSearchable() {
        super(() -> App.get().appCase);
    }

    public MetadataSearchable(String field) throws IOException {
        super(() -> App.get().appCase, field);
    }
}

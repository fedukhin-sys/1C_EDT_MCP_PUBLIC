package ru.fedukhin.edt.mcp.tests.tools.infobase;

import java.nio.file.Path;

/**
 * Как {@code InfobaseSynchronizationStateStore} EDT для чтения снимка без держателя: класс ищется по имени в пакете
 * делегата ({@code EdtSyncSnapshot.previous}), поэтому лежит в пакете {@link SyncV2Fakes.SnapshotDelegate}.
 */
public final class InfobaseSynchronizationStateStore {

    /** Что отдаст {@code readState} следующего экземпляра. */
    static volatile Object persisted;
    /** Не {@code null} — {@code readState} падает. */
    static volatile RuntimeException failure;

    private final Path location;

    public InfobaseSynchronizationStateStore(Path location, Object parser) {
        this.location = location;
    }

    public Object readState() {
        if (failure != null) throw failure;
        return location == null ? null : persisted;
    }
}

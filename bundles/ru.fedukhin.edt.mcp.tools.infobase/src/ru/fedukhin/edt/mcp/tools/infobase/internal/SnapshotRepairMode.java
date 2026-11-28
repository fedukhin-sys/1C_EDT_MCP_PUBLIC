package ru.fedukhin.edt.mcp.tools.infobase.internal;

/** Режим ремонта выбирается по явному имени. По умолчанию EDT повторит сравнение с базой. */
public enum SnapshotRepairMode {
    RESET("reset"), MARK("mark"), FULL_RESYNC("fullResync"), DOWNGRADE_FORMAT("downgradeFormat");

    public final String wire;
    SnapshotRepairMode(String wire) { this.wire = wire; }

    public static SnapshotRepairMode parse(String name) {
        if (name == null) return RESET;
        for (var mode : values()) if (mode.wire.equals(name)) return mode;
        throw new IllegalArgumentException("Неизвестный режим ремонта снимка: " + name);
    }
}

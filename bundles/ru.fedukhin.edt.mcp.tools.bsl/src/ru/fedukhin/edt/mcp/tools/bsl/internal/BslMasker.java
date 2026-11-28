package ru.fedukhin.edt.mcp.tools.bsl.internal;

/** Совместимый вход для инструментов, использующих маску BSL. */
public final class BslMasker {
    private BslMasker() {}

    public static String mask(String text) {
        return ru.fedukhin.edt.mcp.tools.quality.internal.BslMasker.mask(text);
    }
}

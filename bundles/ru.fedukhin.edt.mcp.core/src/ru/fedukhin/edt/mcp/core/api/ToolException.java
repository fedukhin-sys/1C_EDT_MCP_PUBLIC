package ru.fedukhin.edt.mcp.core.api;

public class ToolException extends Exception {
    private static final long serialVersionUID = 1L;

    /** Штатный отказ до явного согласия пользователя на запрошенное действие. */
    public static final class ConfirmationRequired extends ToolException {
        private static final long serialVersionUID = 1L;

        public ConfirmationRequired(String message) {
            super(message);
        }
    }

    public ToolException(String message) {
        super(message);
    }

    public ToolException(String message, Throwable cause) {
        super(message, cause);
    }
}

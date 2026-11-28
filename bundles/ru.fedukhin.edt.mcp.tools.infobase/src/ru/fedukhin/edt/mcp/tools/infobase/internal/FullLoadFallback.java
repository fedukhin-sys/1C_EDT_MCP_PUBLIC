package ru.fedukhin.edt.mcp.tools.infobase.internal;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Настройка EDT {@code fullUpdateOnIncrementalFailureEnabled} («Включить полную загрузку при ошибке инкрементального
 * обновления», по умолчанию {@code true}): сбой дельты на замке поддержки молча переводит деплой в полную загрузку.
 * На время деплоя в основную конфигурацию без {@code allowFullLoad} она выключается и возвращается в {@code finally}
 * (dep.A1). {@code flush} не вызывается, но EDT сама сохраняет настройки вместе с рабочей областью: сбой процесса после
 * такого сохранения может оставить на диске {@code false}.
 *
 * <p>Счётчик: два одновременных деплоя в разные базы не должны вернуть настройку раньше времени и оставить её
 * выключенной. Настройки на этой ветке EDT нет — запись ничего не меняет.
 */
@Singleton
public final class FullLoadFallback {

    /** Значение настройки в области экземпляра; {@code null} — не задано, действует умолчание EDT. */
    public interface Store {
        String get();

        void set(String value);
    }

    /** Возврат настройки; повторный вызов безвреден. */
    @FunctionalInterface
    public interface Restore {
        void run();
    }

    static final String QUALIFIER = "com._1c.g5.v8.dt.platform.services.core";
    static final String KEY = "fullUpdateOnIncrementalFailureEnabled";

    private final Store store;
    private int holders;
    private String saved;

    /** Настройки EDT, область экземпляра. Один на бандл: счётчик общий для всех деплоев. */
    @Inject
    public FullLoadFallback() {
        this(instanceScope());
    }

    public FullLoadFallback(Store store) {
        this.store = store;
    }

    private static Store instanceScope() {
        return new Store() {
            @Override public String get() {
                return node().get(KEY, null);
            }

            @Override public void set(String value) {
                if (value == null) node().remove(KEY);
                else node().put(KEY, value);
            }

            private org.eclipse.core.runtime.preferences.IEclipsePreferences node() {
                return org.eclipse.core.runtime.preferences.InstanceScope.INSTANCE.getNode(QUALIFIER);
            }
        };
    }

    /** Ничего не трогает: для швов тестов, которым настройка не важна. */
    public static FullLoadFallback none() {
        return new FullLoadFallback((Store) null);
    }

    /** Выключает откат в полную загрузку до вызова {@link Restore#run()}. */
    public synchronized Restore disable() {
        if (store == null) return () -> { };
        if (holders == 0) {
            saved = store.get();
            store.set(Boolean.FALSE.toString());
        }
        holders++;
        boolean[] done = new boolean[1];
        return () -> release(done);
    }

    private synchronized void release(boolean[] done) {
        if (done[0]) return;
        done[0] = true;
        if (--holders == 0) store.set(saved);
    }
}

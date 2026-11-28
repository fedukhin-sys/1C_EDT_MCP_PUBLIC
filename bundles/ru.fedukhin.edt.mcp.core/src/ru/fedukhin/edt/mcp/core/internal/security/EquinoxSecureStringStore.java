package ru.fedukhin.edt.mcp.core.internal.security;

import org.eclipse.equinox.security.storage.ISecurePreferences;
import org.eclipse.equinox.security.storage.SecurePreferencesFactory;
import org.eclipse.equinox.security.storage.StorageException;

public class EquinoxSecureStringStore implements ISecureStringStore {

    private static final String NODE = "ru.fedukhin.edt.mcp.core";

    private final ISecurePreferences node;

    public EquinoxSecureStringStore() {
        this(SecurePreferencesFactory.getDefault().node(NODE));
    }

    /** Test seam. */
    EquinoxSecureStringStore(ISecurePreferences node) {
        this.node = node;
    }

    /**
     * @return значение либо {@code null}, если его нет
     * @throws IllegalStateException хранилище недоступно (например, пользователь не ввёл
     *     мастер-пароль). Раньше сбой отдавался как {@code null}, неотличимо от «значения нет», —
     *     и вызывающий {@link SecureTokenStore} молча генерировал новое: bearer-токен ротировался
     *     (клиенты отваливались), а вместе с ним и HMAC-ключ приватности, из-за чего псевдонимы
     *     ПДн переставали совпадать с выданными раньше.
     */
    @Override public String get(String key) {
        try { return node.get(key, null); }
        catch (StorageException e) {
            throw new IllegalStateException("Cannot read secure value '" + key
                + "': secure storage unavailable", e);
        }
    }

    /**
     * @throws IllegalStateException запись не удалась. На чистом профиле это обычно временно: у Equinox
     *     {@code JavaEncryption.init()} ставит флаг готовности сразу, а алгоритмы задаёт в Job
     *     (не на потоке UI, см. {@code UICallbackProvider.execute}). Пока IDE стартует, JobManager
     *     приостановлен ({@code IDEApplication.start}), {@code Job.join} возвращается без ожидания, и
     *     {@code SecretKeyFactory.getInstance(null)} падает NPE «null algorithm name». Значение не записано,
     *     следующая попытка после старта проходит. Внутренний API Equinox здесь не трогаем: на старой
     *     ветке EDT он может быть другим.
     */
    @Override public void put(String key, String value) {
        try { node.put(key, value, true); }
        catch (StorageException e) { throw new IllegalStateException("Cannot persist secure value", e); }
        catch (NullPointerException e) {
            throw new IllegalStateException("хранилище секретов Eclipse ещё инициализируется (первый запуск "
                + "на этом профиле)", e);
        }
    }

    /**
     * Без явного сброса Equinox пишет файл только при остановке фреймворка. При
     * нескольких инстанциях EDT это означает, что сгенерированный секрет невидим
     * соседям и может быть перетёрт тем, кто выключится последним.
     */
    @Override public void flush() {
        try { node.flush(); }
        catch (java.io.IOException e) {
            throw new IllegalStateException("Cannot flush secure storage", e);
        }
    }
}

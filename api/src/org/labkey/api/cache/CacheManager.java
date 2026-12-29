/*
 * Copyright (c) 2010-2026 LabKey Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.labkey.api.cache;

import org.apache.commons.lang3.time.DateUtils;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;
import org.labkey.api.cache.ehcache.EhCacheProvider;
import org.labkey.api.collections.CollectionUtils;
import org.labkey.api.data.Container;
import org.labkey.api.data.ContainerManager;
import org.labkey.api.data.Project;
import org.labkey.api.exp.property.Domain;
import org.labkey.api.exp.property.DomainProperty;
import org.labkey.api.mbean.LabKeyManagement;
import org.labkey.api.security.User;
import org.labkey.api.util.GUID;
import org.labkey.api.util.logging.LogHelper;

import java.lang.ref.Reference;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

public class CacheManager
{
    private static final Logger LOG = LogHelper.getLogger(CacheManager.class, "General cache information");

    // TODO: Millisecond granularity seems misleading (EhCache uses seconds) and silly
    public static final long SECOND = DateUtils.MILLIS_PER_SECOND;
    public static final long MINUTE = DateUtils.MILLIS_PER_MINUTE;
    public static final long HOUR = DateUtils.MILLIS_PER_HOUR;
    public static final long DAY = DateUtils.MILLIS_PER_DAY;
    public static final long WEEK = DAY * 7;
    public static final long MONTH = DAY * 30;
    public static final long YEAR = DAY * 365;

    public static final long DEFAULT_TIMEOUT = HOUR;
    public static final int DEFAULT_CACHE_SIZE = 5000;

    // Set useCache = false to completely disable all caching... and slow your server to a near halt. Possibly useful for
    // reproducing CacheLoader reentrancy problems, but not much else.
    private static final boolean useCache = true;
    private static final CacheProvider PROVIDER = useCache ? EhCacheProvider.getInstance() : new NoopCacheProvider();

    private static final List<TrackingCache<?, ?>> KNOWN_CACHES = new LinkedList<>();

    private static final List<CacheListener> LISTENERS = new CopyOnWriteArrayList<>();

    /** Marker indicating unlimited entries or unlimited time-to-live (do not expire entries) */
    public static final int UNLIMITED = 0;

    // Key classes whose caches store a cheaper surrogate key. Matched on the exact declared key class.
    private static final Map<Class<?>, Function<SimpleCache<?, ?>, SimpleCache<?, ?>>> KEY_MAPPINGS = Map.of(
        Container.class, cache -> new ContainerKeySimpleCache<>((SimpleCache<GUID, ?>) cache),
        // User cache keys are rare, but might as well make them efficient. UserKeySimpleCache keys on UserId alone,
        // which means that limited, elevated, and normal users all share the same entries.
        User.class, cache -> new UserKeySimpleCache<>((SimpleCache<Integer, ?>) cache)
    );

    @SuppressWarnings("unchecked")
    private static <K, V> SimpleCache<K, V> getSimpleCache(@NotNull Class<K> keyClass, int limit, long defaultTimeToLive, long defaultTimeToIdle, String debugName, boolean temporary)
    {
        SimpleCache<?, ?> cache = PROVIDER.getSimpleCache(debugName, limit, defaultTimeToLive, defaultTimeToIdle, temporary);
        Function<SimpleCache<?, ?>, SimpleCache<?, ?>> mapping = KEY_MAPPINGS.get(keyClass);
        return (SimpleCache<K, V>) (null == mapping ? cache : mapping.apply(cache));
    }

    /** Returns a cache implementation specialized for keyClass, if one is registered */
    public static <K, V> TrackingCache<K, V> getCache(@NotNull Class<K> keyClass, int limit, long defaultTimeToLive, String debugName)
    {
        return getCache(keyClass, limit, defaultTimeToLive, UNLIMITED, debugName);
    }

    /** Like {@link #getCache(Class, int, long, String)}, but entries also expire defaultTimeToIdle ms after their last get or put */
    public static <K, V> TrackingCache<K, V> getCache(@NotNull Class<K> keyClass, int limit, long defaultTimeToLive, long defaultTimeToIdle, String debugName)
    {
        CacheWrapper<K, V> cache = new CacheWrapper<>(getSimpleCache(keyClass, limit, defaultTimeToLive, defaultTimeToIdle, debugName, false), keyClass, debugName, null, Thread.currentThread().getStackTrace());
        addToKnownCaches(cache);  // Permanent cache -- hold onto it
        LabKeyManagement.register(cache.createDynamicMBean(), debugName, "Cache");
        return cache;
    }

    public static <K, V> BlockingCache<K, V> getBlockingCache(@NotNull Class<K> keyClass, int limit, long defaultTimeToLive, String debugName, @Nullable CacheLoader<K, V> loader)
    {
        TrackingCache<K, Wrapper<V>> cache = getCache(keyClass, limit, defaultTimeToLive, debugName);
        return new BlockingCache<>(cache, loader);
    }

    // Temporary caches must be closed when no longer needed. Their statistics can accumulate to another cache's stats.
    public static <K, V> Cache<K, V> getTemporaryCache(@NotNull Class<K> keyClass, int limit, long defaultTimeToLive, String debugName, @Nullable Stats stats)
    {
        return new CacheWrapper<>(getSimpleCache(keyClass, limit, defaultTimeToLive, UNLIMITED, debugName, true), keyClass, debugName, stats, null);
    }

    private static final Cache<String, Object> SHARED_CACHE = getCache(String.class, 10000, DEFAULT_TIMEOUT, "Shared");

    public static <V> Cache<String, V> getSharedCache()
    {
        return (Cache<String, V>)SHARED_CACHE;
    }

    // We hold onto "permanent" caches so memtracker can clear them and admin console can report statistics on them
    private static void addToKnownCaches(TrackingCache<?, ?> cache)
    {
        synchronized (KNOWN_CACHES)
        {
            KNOWN_CACHES.add(cache);

            LOG.trace("Known caches: {}", KNOWN_CACHES.size());
        }
    }

    public static void clearAllKnownCaches()
    {
        synchronized (KNOWN_CACHES)
        {
            KNOWN_CACHES.forEach(TrackingCache::clear);
        }

        fireClearCaches();
    }

    // Return a copy of KNOWN_CACHES for reporting statistics
    public static List<TrackingCache<?, ?>> getKnownCaches()
    {
        synchronized (KNOWN_CACHES)
        {
            return new ArrayList<>(KNOWN_CACHES);
        }
    }

    private static void fireClearCaches()
    {
        LISTENERS.forEach(CacheListener::clearCaches);
    }

    public static void addListener(CacheListener listener)
    {
        LISTENERS.add(listener);
    }

    public static void removeListener(CacheListener listener)
    {
        LISTENERS.remove(listener);
    }

    public static CacheStats getCacheStats(TrackingCache<?, ?> cache)
    {
        return new CacheStats(cache, cache.getStats(), cache.size());
    }

    public static CacheStats getTransactionCacheStats(TrackingCache<?, ?> cache)
    {
        return new CacheStats(cache, cache.getTransactionStats(), 0);
    }

    public static void shutdown()
    {
        PROVIDER.shutdown();
    }

    private static final Set<Class<?>> CLASSES = new HashSet<>();

    // Validate a cached value. Log errors for mutable collections/arrays and for values holding Container or User objects.
    public static <K, V> void validate(String debugName, K key, @Nullable V value)
    {
        if (value instanceof Wrapper<?>)
            return;

        String valueDescription = CollectionUtils.getModifiableCollectionMapOrArrayType(value);

        if (null != valueDescription)
        {
            LOG.error("{} attempted to cache {}, which could be mutated by callers, at key {}", debugName, valueDescription, key);
        }

        // Flag values that hold a Container, User, or domain object
        analyzeValue(value, debugName, null, 1, CLASSES, LOG::error);
    }

    private static final int MAX_DEPTH = 4;

    // Domains go stale when saved, and domain saves don't clear other caches
    private static final List<Class<?>> DOMAIN_TYPES = List.of(Domain.class, DomainProperty.class);
    private static final List<Class<?>> UNSAFE_TYPES = List.of(Container.class, User.class, Project.class, Domain.class, DomainProperty.class);

    /** Returns the unsafe type a field declares, or the domain type it declares as a type argument (e.g., List&lt;DomainProperty&gt;), or null */
    private static @Nullable Class<?> getUnsafeType(Field field)
    {
        boolean exempt = field.isAnnotationPresent(InvalidatedOnDomainSave.class);
        Class<?> type = field.getType();
        if (UNSAFE_TYPES.stream().anyMatch(u -> u.isAssignableFrom(type)) && !(exempt && isDomainType(type)))
            return type;

        // Type arguments are checked for domain types only: Supplier<Container> and the user cache's maps are safe
        if (!exempt && field.getGenericType() instanceof ParameterizedType pt)
        {
            for (Type arg : pt.getActualTypeArguments())
            {
                Type raw = arg instanceof ParameterizedType p ? p.getRawType() : arg;
                if (raw instanceof Class<?> c && isDomainType(c))
                    return c;
            }
        }

        return null;
    }

    private static boolean isDomainType(Class<?> type)
    {
        return DOMAIN_TYPES.stream().anyMatch(u -> u.isAssignableFrom(type));
    }

    private static void analyzeValue(@Nullable Object value, String cacheName, @Nullable String fieldPath, int depth, Set<Class<?>> analyzed, BiConsumer<String, Object[]> error)
    {
        if (value != null && depth < MAX_DEPTH)
        {
            Class<?> clazz = value.getClass();

            if (value instanceof Map<?, ?> m)
            {
                m.entrySet().stream()
                    .findFirst()
                    .ifPresent(entry -> {
                        analyzeValue(entry.getKey(), cacheName, safeAppend(fieldPath, "Map", "_key"), depth + 1, analyzed, error);
                        analyzeValue(entry.getValue(), cacheName, safeAppend(fieldPath, "Map", "_value"), depth + 1, analyzed, error);
                    });
            }
            else if (value instanceof Collection<?> coll)
            {
                coll.stream()
                    .findFirst()
                    .ifPresent(element -> analyzeValue(element, cacheName, safeAppend(fieldPath, coll.getClass().getSimpleName(), "get(0)"), depth + 1, analyzed, error));
            }
            else if (clazz.isArray() && Array.getLength(value) > 0)
            {
                analyzeValue(Array.get(value, 0), cacheName, safeAppend(fieldPath, "Array", "[0]"), depth + 1, analyzed, error);
            }
            else if (value instanceof Reference<?> ref)
            {
                analyzeValue(ref, cacheName, fieldPath, depth + 1, analyzed, error);
            }
            else if (isDomainType(clazz))
            {
                error.accept("Cached value is an unsafe object - {}: {} ({})", new Object[]{cacheName, fieldPath, clazz.getName()});
            }
            else if (analyzed.add(clazz))
            {
                for (Field field : getAllInstanceFields(clazz))
                {
                    String newFieldPath = safeAppend(fieldPath, clazz.getSimpleName(), field.getName());
                    Class<?> unsafeType = getUnsafeType(field);

                    if (unsafeType != null)
                    {
                        error.accept("Cached value holds an unsafe object - {}: {} field {} ({})", new Object[]{cacheName, clazz.getName(), newFieldPath, unsafeType.getName()});
                    }
                    else if (!field.isAnnotationPresent(InvalidatedOnDomainSave.class))
                    {
                        try
                        {
                            field.setAccessible(true);
                            Object val = field.get(value);
                            analyzeValue(val, cacheName, newFieldPath, depth + 1, analyzed, error);
                        }
                        catch (InaccessibleObjectException e)
                        {
                            LOG.debug("{}: {} field {} ({}): inaccessible member", cacheName, clazz.getName(), newFieldPath, field.getType().getName());
                        }
                        catch (IllegalAccessException e)
                        {
                            LOG.debug("{}: {} field {} ({}): exception attempting to access", cacheName, clazz.getName(), newFieldPath, field.getType().getName(), e);
                        }
                    }
                }
            }
        }
    }

    private static String safeAppend(@Nullable String fieldPath, @NotNull String currentClass, @NotNull String fieldName)
    {
        return (fieldPath == null ? currentClass : fieldPath) + "." + fieldName;
    }

    // Recurse up the class hierarchy
    private static List<Field> getAllInstanceFields(Class<?> clazz)
    {
        if (clazz == null)
        {
            return Collections.emptyList();
        }

        List<Field> result = new ArrayList<>(getAllInstanceFields(clazz.getSuperclass()));
        List<Field> filteredFields = Arrays.stream(clazz.getDeclaredFields())
            .filter(field -> !Modifier.isStatic(field.getModifiers()))
            .toList();
        result.addAll(filteredFields);
        return result;
    }

    /* This interface allows a Collection to declare itself immutable when being added to a cache */
    public interface Sealable
    {
        boolean isSealed();
    }

    public static class TestCase extends Assert
    {
        private record HoldsDomain(Domain domain) {}
        private record HoldsProperties(List<DomainProperty> properties) {}
        private record HoldsInvalidatedDomain(@InvalidatedOnDomainSave("test") Domain domain) {}
        private record HoldsContainerSupplier(Supplier<Container> container) {}
        private record HoldsUsers(List<User> users) {}

        @Test
        public void testDomainHoldersFlagged()
        {
            record Case(Object value, boolean flagged) {}
            for (Case c : List.of(
                new Case(new HoldsDomain(null), true),
                new Case(new HoldsProperties(List.of()), true),
                new Case(new HoldsInvalidatedDomain(null), false),
                new Case(new HoldsContainerSupplier(null), false),
                new Case(new HoldsUsers(List.of()), false)))
            {
                List<Object[]> errors = new ArrayList<>();
                analyzeValue(c.value(), "test", null, 1, new HashSet<>(), (_, args) -> errors.add(args));
                assertEquals(c.value().getClass().getSimpleName(), c.flagged(), !errors.isEmpty());
            }
        }

        @Test
        public void testContainerKeyRejected()
        {
            try (Cache<Object, String> cache = getTemporaryCache(Object.class, 10, MINUTE, "Container key test", null))
            {
                Container c = ContainerManager.createFakeContainer("CacheKeyTest", null);
                assertThrows(IllegalArgumentException.class, () -> cache.put(c, "value"));
                assertThrows(IllegalArgumentException.class, () -> cache.put(c, "value", MINUTE));
                assertThrows(IllegalArgumentException.class, () -> cache.get(c, null, (key, argument) -> "loaded"));
                assertFalse(cache.getKeys().findAny().isPresent());

                cache.put(c.getEntityId(), "value");
                assertEquals("value", cache.get(c.getEntityId()));
            }
        }

        @Test
        public void testUserKeyRejected()
        {
            try (Cache<Object, String> cache = getTemporaryCache(Object.class, 10, MINUTE, "User key test", null))
            {
                assertThrows(IllegalArgumentException.class, () -> cache.put(User.guest, "value"));
                assertThrows(IllegalArgumentException.class, () -> cache.get(User.guest, null, (key, argument) -> "loaded"));
                assertFalse(cache.getKeys().findAny().isPresent());
            }
        }
    }
}

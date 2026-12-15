package org.example.projectCom.domain.service.panelService.myCache;

import java.util.*;

public class MyCache<K, V> implements HwCache<K, V> {
    private final Map<K, V> cache = Collections.synchronizedMap(new HashMap<>());

    @Override
    public void put(K key, V value) {
        cache.put(key, value);
    }

    @Override
    public void remove(K key) {
        cache.remove(key);
    }

    @Override
    public V get(K key) {
        return cache.get(key);
    }


    public List<V> getAll() {
        synchronized (cache) {
            return new ArrayList<>(cache.values());
        }
    }
}
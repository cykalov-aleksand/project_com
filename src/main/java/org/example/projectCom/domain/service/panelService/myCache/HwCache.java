package org.example.projectCom.domain.service.panelService.myCache;

import java.util.List;

public interface HwCache<K, V> {

    void put(K key, V value);

    void remove(K key);

    V get(K key);

    List<V> getAll();
}

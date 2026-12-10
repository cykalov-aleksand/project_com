package org.example.projectCom.domain.service.panelService.myCache;

public interface HwListener<K, V> {
    void notify(K key, V value, String action);
}

package org.example.projectCom.webSocket.service;


import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;


@Service
public class AgentStatusService {
    private final SimpMessagingTemplate messagingTemplate;
    // Ключ — имя пользователя (principal.getName()), значение — статус
    private final ConcurrentHashMap<String, AgentStatus> agents = new ConcurrentHashMap<>();
    private final Map<String, Long> lastActivity = new ConcurrentHashMap<>();

    public AgentStatusService(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    public void setConnected(String username) {
        agents.put(username, new AgentStatus(true, LocalDateTime.now()));
        publish(username, true);
    }


    public AgentStatus getStatus(String username) {
        return agents.getOrDefault(username, new AgentStatus(false, null));
    }

    // Вспомогательный класс (можно сделать статическим внутри сервиса или отдельным DTO)
    public record AgentStatus(boolean connected, LocalDateTime lastSeen) {
    }

    public record AgentStatusEvent(String username, boolean connected) {
    }

    private void publish(String username, boolean connected) {
        messagingTemplate.convertAndSend("/topic/agent-status",
                new AgentStatusEvent(username, connected));
    }

    public void touch(String username) {
        lastActivity.put(username, System.currentTimeMillis());
    }

    public List<String> findStaleUsers(long timeoutMs) {
        long now = System.currentTimeMillis();
        List<String> stale = new ArrayList<>();
        lastActivity.forEach((user, ts) -> {
            if (now - ts > timeoutMs) stale.add(user);
        });
        return stale;
    }

    public void setDisconnected(String username) {
        agents.remove(username);
        lastActivity.remove(username);   // не забываем чистить время активности
        publish(username, false);
    }

    public boolean isStale(String username, long timeoutMs) {
        Long ts = lastActivity.get(username);
        return ts != null && System.currentTimeMillis() - ts > timeoutMs;
    }
}


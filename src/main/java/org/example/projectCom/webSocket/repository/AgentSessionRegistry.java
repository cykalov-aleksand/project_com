package org.example.projectCom.webSocket.repository;

import org.springframework.stereotype.Service;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AgentSessionRegistry {

    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();

    public void register(String username, WebSocketSession session) {
        WebSocketSession old = sessions.put(username, session);
        if (old != null && old.isOpen()) {
            try {
                old.close();
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * Удаляет регистрацию пользователя, только если указанная сессия — текущая.
     * Нужен для корректной обработки вытеснения: при переподключении агента новая
     * сессия замещает старую, и закрытие старого соединения не должно приводить
     * к установке статуса «отключён» для уже подключённого агента.
     *
     * @return true, если текущая сессия была удалена; false, если в реестре
     * зарегистрирована другая сессия (или пользователь не зарегистрирован)
     */
    public boolean unregister(String username, WebSocketSession session) {
        return sessions.remove(username, session); // удалит, только если это та же сессия
    }

    public WebSocketSession get(String username) {
        return sessions.get(username);
    }

    public boolean isConnected(String username) {
        WebSocketSession s = sessions.get(username);
        return s != null && s.isOpen();
    }
}

package org.example.projectCom.unit.webSocket.repository;

import org.example.projectCom.webSocket.repository.AgentSessionRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;


@ExtendWith(MockitoExtension.class)
class AgentSessionRegistryTest {

    private static final String USER = "alex";

    @Mock
    private WebSocketSession session1;
    @Mock
    private WebSocketSession session2;

    private AgentSessionRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new AgentSessionRegistry();
    }

    // ---------- get ----------

    @Test
    @DisplayName("get по неизвестному пользователю: null")
    void getUnknownUserReturnsNull() {
        assertNull(registry.get(USER));
    }

    @Test
    @DisplayName("register затем get: возвращает зарегистрированную сессию")
    void registerThenGet() {
        registry.register(USER, session1);

        assertSame(session1, registry.get(USER));
    }

    // ---------- isConnected ----------

    @Test
    @DisplayName("isConnected: нет сессии — false")
    void connectedWithoutSession() {
        assertFalse(registry.isConnected(USER));
    }

    @Test
    @DisplayName("isConnected: сессия открыта — true")
    void connectedWithOpenSession() {
        when(session1.isOpen()).thenReturn(true);
        registry.register(USER, session1);

        assertTrue(registry.isConnected(USER));
    }

    @Test
    @DisplayName("isConnected: сессия есть, но закрыта — false")
    void connectedWithClosedSession() {
        when(session1.isOpen()).thenReturn(false);
        registry.register(USER, session1);

        assertFalse(registry.isConnected(USER));
    }

    // ---------- register: вытеснение старой сессии ----------

    @Test
    @DisplayName("Повторный register: старая открытая сессия закрывается, get возвращает новую")
    void registerClosesOldOpenSession() throws IOException {
        when(session1.isOpen()).thenReturn(true);

        registry.register(USER, session1);
        registry.register(USER, session2);

        assertSame(session2, registry.get(USER));
        verify(session1, times(1)).close();
    }

    @Test
    @DisplayName("Повторный register: старая закрытая сессия не закрывается повторно")
    void registerDoesNotCloseOldClosedSession() throws IOException {
        when(session1.isOpen()).thenReturn(false);

        registry.register(USER, session1);
        registry.register(USER, session2);

        assertSame(session2, registry.get(USER));
        verify(session1, never()).close();
    }

    @Test
    @DisplayName("Первый register: закрывать нечего, close не вызывается")
    void firstRegisterDoesNotCloseAnything() throws IOException {
        registry.register(USER, session1);

        verify(session1, never()).close();
    }

    // ---------- unregister ----------
    @Test
    @DisplayName("unregister по неизвестному пользователю: ничего не ломается")
    void unregisterUnknownUserIsSafe() {
        assertDoesNotThrow(() -> registry.unregister(USER, session1));
    }

    @Test
    @DisplayName("unregister той же сессии: сессия удалена, результат true")
    void unregisterSameSessionRemoves() {
        registry.register(USER, session1);

        assertTrue(registry.unregister(USER, session1));
        assertNull(registry.get(USER));
    }

    @Test
    @DisplayName("unregister чужой сессии: регистрация не трогается, результат false")
    void unregisterForeignSessionKeepsRegistration() {
        registry.register(USER, session1);

        assertFalse(registry.unregister(USER, session2));
        assertSame(session1, registry.get(USER));
    }

    @Test
    @DisplayName("unregister после вытеснения: старая сессия возвращает false — сигнал хендлеру не гасить статус")
    void unregisterDisplacedSessionReturnsFalse() {
        when(session1.isOpen()).thenReturn(true);

        registry.register(USER, session1);
        registry.register(USER, session2); // вытеснение: session1 закрыта реестром

        assertFalse(registry.unregister(USER, session1)); // закрытие старой сессии доехало сюда позже
        assertSame(session2, registry.get(USER));
    }

    @Test
    @DisplayName("Конкурентные register/unregister не роняют реестр и не теряют сессию")
    void concurrentRegisterUnregister() throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                for (int j = 0; j < 100; j++) {
                    registry.register(USER, session1);
                    registry.get(USER);
                    registry.unregister(USER, session1);
                }
            });
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
    }
}


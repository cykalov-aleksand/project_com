package org.example.projectCom.unit.transport;

import org.example.projectCom.transport.AgentTransport;
import org.example.projectCom.transport.protocol.ExchangeStatus;
import org.example.projectCom.transport.protocol.PanelExchangeResult;
import org.example.projectCom.transport.protocol.PanelFrameBuilder;
import org.example.projectCom.webSocket.repository.AgentSessionRegistry;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AgentTransportTest {

    private static final String USER = "alex";
    private static final byte[] PAYLOAD = {0x01, 0x02};
    // кадр обязан быть не короче 6 байт — иначе FrameEcho.matches вернёт false по длине
    private static final byte[] FRAME = {0x55, 0x01, 0x02, 0x7A, 0x00, 0x0D};

    @Mock
    private AgentSessionRegistry registry;
    @Mock
    private PanelFrameBuilder frames;
    @Mock
    private WebSocketSession session;

    private AgentTransport transport;
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void setUp() {
        // конструктор от @RequiredArgsConstructor: (registry, frames, mapper)
        transport = new AgentTransport(1, registry, frames, json);
        // exchange приватный — тестируем через writePanelAsync,
        // поэтому в каждом тесте кладём пользователя в SecurityContext
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(USER, "n/a"));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // ---------- Агент не подключён ----------

    @Test
    @DisplayName("Сессии нет: PORT_CLOSED, отправки и построения кадра не было")
    void noSessionReturnsPortClosed() throws Exception {
        when(registry.get(USER)).thenReturn(null);

        PanelExchangeResult result = transport.writePanelAsync(1L, PAYLOAD)
                .get(2, TimeUnit.SECONDS);

        assertEquals(ExchangeStatus.PORT_CLOSED, result.status());
        verify(frames, never()).buildWrite(any());
        verify(session, never()).sendMessage(any());
    }

    @Test
    @DisplayName("Сессия есть, но закрыта: тоже PORT_CLOSED")
    void closedSessionReturnsPortClosed() throws Exception {
        when(registry.get(USER)).thenReturn(session);
        when(session.isOpen()).thenReturn(false);

        PanelExchangeResult result = transport.writePanelAsync(1L, PAYLOAD)
                .get(2, TimeUnit.SECONDS);

        assertEquals(ExchangeStatus.PORT_CLOSED, result.status());
        verify(session, never()).sendMessage(any());
    }

    // ---------- Успешный обмен ----------

    @Test
    @DisplayName("Ответ совпал с эхом: DELIVERED с первой попытки, одна отправка")
    void successOnFirstAttempt() throws Exception {
        when(registry.get(USER)).thenReturn(session);
        when(session.isOpen()).thenReturn(true);
        when(frames.buildWrite(PAYLOAD)).thenReturn(FRAME);
        // агент «отвечает» сразу при получении команды — эхо равно кадру
        doAnswer(inv -> completeFromMessage(inv.getArgument(0), FRAME))
                .when(session).sendMessage(any());

        PanelExchangeResult result = transport.writePanelAsync(1L, PAYLOAD)
                .get(2, TimeUnit.SECONDS);

        assertEquals(ExchangeStatus.DELIVERED, result.status());
        verify(session, times(1)).sendMessage(any());
    }

    // ---------- Неуспешные попытки ----------

    @Test
    @DisplayName("Эхо не совпало: ровно 3 попытки, итог NO_RESPONSE с сохранённым кадром")
    void echoMismatchRetriesThreeTimes() throws Exception {
        when(registry.get(USER)).thenReturn(session);
        when(session.isOpen()).thenReturn(true);
        when(frames.buildWrite(PAYLOAD)).thenReturn(FRAME);
        // ответ той же длины, но с другим шестым байтом — честное несовпадение эха
        doAnswer(inv -> completeFromMessage(inv.getArgument(0),
                new byte[]{0x55, 0x01, 0x02, 0x7A, 0x00, 0x79}))
                .when(session).sendMessage(any());

        PanelExchangeResult result = transport.writePanelAsync(1L, PAYLOAD)
                .get(5, TimeUnit.SECONDS);

        assertEquals(ExchangeStatus.NO_RESPONSE, result.status());
        assertArrayEquals(FRAME, result.request());
        verify(session, times(3)).sendMessage(any());
    }

    @Test
    @DisplayName("Ошибка отправки не прерывает цикл: 3 попытки, итог NO_RESPONSE")
    void sendFailureRetriesThreeTimes() throws Exception {
        when(registry.get(USER)).thenReturn(session);
        when(session.isOpen()).thenReturn(true);
        when(frames.buildWrite(PAYLOAD)).thenReturn(FRAME);
        doThrow(new IOException("канал отвалился")).when(session).sendMessage(any());

        PanelExchangeResult result = transport.writePanelAsync(1L, PAYLOAD)
                .get(5, TimeUnit.SECONDS);

        assertEquals(ExchangeStatus.NO_RESPONSE, result.status());
        verify(session, times(3)).sendMessage(any());
    }

    // ---------- Метод complete ----------

    @Test
    @DisplayName("complete с неизвестным requestId: тихо игнорируется")
    void completeWithUnknownRequestIdIsIgnored() {
        assertDoesNotThrow(() -> transport.complete("no-such-id", new byte[]{1, 2, 3}));
    }

    // ---------- Медленный тест ----------

    @Test
    @DisplayName("Агент молчит: 3 таймаута по 1 секунде, итог NO_RESPONSE (~3 сек)")
    void timeoutRetriesThreeTimes() throws Exception {
        when(registry.get(USER)).thenReturn(session);
        when(session.isOpen()).thenReturn(true);
        when(frames.buildWrite(PAYLOAD)).thenReturn(FRAME);
        // sendMessage ничего не делает — ответ никогда не приходит

        PanelExchangeResult result = transport.writePanelAsync(1L, PAYLOAD)
                .get(5, TimeUnit.SECONDS);

        assertEquals(ExchangeStatus.NO_RESPONSE, result.status());
        verify(session, times(3)).sendMessage(any());
    }


    // ---------- Вспомогательное ----------

    /**
     * Разбирает исходящий JSON и «отвечает» агентом — как это сделал бы реальный AgentSocketHandler
     */
    private Void completeFromMessage(TextMessage message, byte[] echo) {
        try {
            JsonNode node = json.readTree(message.getPayload());
            transport.complete(node.path("requestId").asString(), echo);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return null;
    }
}
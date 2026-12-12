package org.example.projectCom.unit.transport.serial;

import com.fazecast.jSerialComm.SerialPort;
import org.example.projectCom.transport.protocol.ExchangeStatus;
import org.example.projectCom.transport.protocol.PanelExchangeResult;
import org.example.projectCom.transport.protocol.PanelFrameBuilder;
import org.example.projectCom.domain.service.SerialPortService;
import org.example.projectCom.errors.SerialPortException;
import org.example.projectCom.transport.serial.PortService;
import org.example.projectCom.transport.serial.SerialWorker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PortServiceTest {

    private static final Long PANEL_ID = 7L;
    private static final byte[] PAYLOAD = {0x01, 0x02};
    // кадр обязан быть не короче 6 байт — иначе FrameEcho.matches вернёт false по длине
    private static final byte[] FRAME = {0x55, 0x01, 0x02, 0x7A, 0x00, 0x0D};
    // ответ той же длины, но с другим шестым байтом — честное несовпадение эха
    private static final byte[] WRONG_ECHO = {0x55, 0x01, 0x02, 0x7A, 0x00, 0x59};

    @Mock
    private SerialPortService serialPortService;
    @Mock private SerialWorker worker;
    @Mock private PanelFrameBuilder frames;
    @Mock private SerialPort port;

    private PortService portService;

    @BeforeEach
    void setUp() {
        portService = new PortService(serialPortService, worker, frames);
    }

    // ---------- Вспомогательное ----------

    /** ЗАМЕНИ конструктор, если SerialPortException — из библиотеки (у jSerialComm три аргумента). */
    private SerialPortException closedPortError() {
        return new SerialPortException("порт занят другой программой");
    }

    // ---------- Порт недоступен ----------

    @Test
    @DisplayName("Порт не открыт: PORT_CLOSED, worker не вызывался, статус «порт закрыт»")
    void portClosedReturnsPortClosed() {
        when(frames.buildWrite(PAYLOAD)).thenReturn(FRAME);
        when(serialPortService.port()).thenThrow(closedPortError());

        PanelExchangeResult result = portService.writePanelAsync(PANEL_ID, PAYLOAD)
                .join();

        assertEquals(ExchangeStatus.PORT_CLOSED, result.status());
        assertEquals("Не передано (порт закрыт)", portService.getStatus(PANEL_ID));
        verify(worker, never()).sendAndAwait(any(), any(), any(), anyInt());
    }

    // ---------- Успешный обмен ----------

    @Test
    @DisplayName("Эхо совпало: DELIVERED с первой попытки, статус «эхо совпало»")
    void successOnFirstAttempt() {
        when(frames.buildWrite(PAYLOAD)).thenReturn(FRAME);
        when(serialPortService.port()).thenReturn(port);
        // агент (железо) вернул кадр обратно — эхо совпало
        when(worker.sendAndAwait(eq(port), eq(FRAME), any(), anyInt()))
                .thenReturn(FRAME);

        PanelExchangeResult result = portService.writePanelAsync(PANEL_ID, PAYLOAD)
                .join();

        assertEquals(ExchangeStatus.DELIVERED, result.status());
        assertEquals("Передано (эхо совпало)", portService.getStatus(PANEL_ID));
        verify(worker, times(1)).sendAndAwait(eq(port), eq(FRAME), any(), anyInt());
    }

    // ---------- Неуспешные попытки ----------

    @Test
    @DisplayName("Эхо не совпало: ровно 3 попытки, итог NO_RESPONSE, статус «эхо не совпало»")
    void echoMismatchRetriesThreeTimes() {
        when(frames.buildWrite(PAYLOAD)).thenReturn(FRAME);
        when(serialPortService.port()).thenReturn(port);
        when(worker.sendAndAwait(eq(port), eq(FRAME), any(), anyInt()))
                .thenReturn(WRONG_ECHO);

        PanelExchangeResult result = portService.writePanelAsync(PANEL_ID, PAYLOAD)
                .join();

        assertEquals(ExchangeStatus.NO_RESPONSE, result.status());
        assertArrayEquals(FRAME, result.request());
        assertEquals("Не передано (нет ответа)", portService.getStatus(PANEL_ID));
        verify(worker, times(3)).sendAndAwait(eq(port), eq(FRAME), any(), anyInt()); }

    @Test
    @DisplayName("Линия молчит: 3 попытки с паузами, итог NO_RESPONSE, статус «нет ответа»")
    void workerThrowsRetriesThreeTimes() {
        when(frames.buildWrite(PAYLOAD)).thenReturn(FRAME);
        when(serialPortService.port()).thenReturn(port);
        when(worker.sendAndAwait(eq(port), eq(FRAME), any(), anyInt()))
                .thenThrow(new RuntimeException("таймаут чтения"));

        PanelExchangeResult result = portService.writePanelAsync(PANEL_ID, PAYLOAD)
                .join();

        assertEquals(ExchangeStatus.NO_RESPONSE, result.status());
        assertEquals("Не передано (нет ответа)", portService.getStatus(PANEL_ID));
        // после 1-й и 2-й попыток паузы по 200 мс — тест укладывается в ~0,4 сек
        verify(worker, times(3)).sendAndAwait(eq(port), eq(FRAME), any(), anyInt());
    }

    // ---------- Статусы ----------

    @Test
    @DisplayName("Статус до первой отправки: «Ожидание»")
    void statusBeforeAnyExchange() {
        assertEquals("Ожидание", portService.getStatus(PANEL_ID));
    }
}

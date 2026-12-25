package org.example.projectCom.unit.transport.serial;

import com.fazecast.jSerialComm.SerialPort;
import org.example.projectCom.errors.SerialPortException;
import org.example.projectCom.transport.serial.SerialWorker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;


@ExtendWith(MockitoExtension.class)
class SerialWorkerTest {

    private static final byte[] PAYLOAD = {0x01, 0x02};
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final int RESPONSE_LENGTH = 6;

    @Mock
    private SerialPort port;

    private SerialWorker worker;

    @BeforeEach
    void setUp() {
        worker = new SerialWorker();
    }

    // ---------- Успех ----------

    @Test
    @DisplayName("Полная запись и полное чтение: возвращается буфер с данными железа")
    void successReturnsFilledBuffer() {
        when(port.writeBytes(any(), anyInt())).thenReturn(PAYLOAD.length);
        when(port.readBytes(any(), anyInt())).thenAnswer(inv -> {
            byte[] buf = inv.getArgument(0);
            buf[0] = 0x55;
            buf[1] = 0x01;
            buf[2] = 0x02;
            buf[3] = 0x7A;
            buf[4] = 0x00;
            buf[5] = 0x0D;
            return buf.length;
        });

        byte[] result = worker.sendAndAwait(port, PAYLOAD, TIMEOUT, RESPONSE_LENGTH);

        assertArrayEquals(new byte[]{0x55, 0x01, 0x02, 0x7A, 0x00, 0x0D}, result);
    }

    @Test
    @DisplayName("Перед чтением выставляется блокирующий режим с таймаутом 5000 мс")
    void timeoutIsSetBeforeRead() {
        when(port.writeBytes(any(), anyInt())).thenReturn(PAYLOAD.length);
        when(port.readBytes(any(), anyInt())).thenReturn(RESPONSE_LENGTH);

        worker.sendAndAwait(port, PAYLOAD, TIMEOUT, RESPONSE_LENGTH);

        int blockingMode = SerialPort.TIMEOUT_READ_BLOCKING | SerialPort.TIMEOUT_WRITE_BLOCKING;
        verify(port).setComPortTimeouts(blockingMode, 5000, 5000);
        // порядок гарантирован InOrder: сначала таймаут, потом чтение
        InOrder inOrder = inOrder(port);
        inOrder.verify(port).setComPortTimeouts(blockingMode, 5000, 5000);
        inOrder.verify(port).readBytes(any(), anyInt());
    }

    // ---------- Ошибки записи ----------

    @Test
    @DisplayName("Порт записал не все байты: SerialPortException с числами в сообщении")
    void shortWriteThrows() {
        when(port.writeBytes(any(), anyInt())).thenReturn(1); // из 2 байт

        SerialPortException e = assertThrows(SerialPortException.class,
                () -> worker.sendAndAwait(port, PAYLOAD, TIMEOUT, RESPONSE_LENGTH));

        assertTrue(e.getMessage().contains("Записано 1 из 2"));
        verify(port, never()).readBytes(any(), anyInt());
        verify(port, never()).setComPortTimeouts(anyInt(), anyInt(), anyInt());
    }

    // ---------- Ошибки чтения ----------

    @Test
    @DisplayName("Порт прочитал меньше, чем нужно: SerialPortException с числами в сообщении")
    void shortReadThrows() {
        when(port.writeBytes(any(), anyInt())).thenReturn(PAYLOAD.length);
        when(port.readBytes(any(), anyInt())).thenReturn(3); // из 6 байт

        SerialPortException e = assertThrows(SerialPortException.class,
                () -> worker.sendAndAwait(port, PAYLOAD, TIMEOUT, RESPONSE_LENGTH));

        assertTrue(e.getMessage().contains("Прочитано 3 из 6"));
    }
}
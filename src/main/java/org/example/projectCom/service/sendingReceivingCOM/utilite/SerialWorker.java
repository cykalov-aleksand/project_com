package org.example.projectCom.service.sendingReceivingCOM.utilite;

import com.fazecast.jSerialComm.SerialPort;
import org.example.projectCom.service.errors.SerialPortException;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Service
public class SerialWorker {
    public byte[] sendAndAwait(SerialPort port, byte[] payload, Duration timeout, int responseLength) {
        int written = port.writeBytes(payload, payload.length);
        if (written != payload.length) {
            throw new SerialPortException("Записано " + written + " из " + payload.length + " байт");
        }

        port.setComPortTimeouts(
                SerialPort.TIMEOUT_READ_BLOCKING | SerialPort.TIMEOUT_WRITE_BLOCKING,
                (int) timeout.toMillis(),
                (int) timeout.toMillis());
        byte[] buf = new byte[responseLength];
        int read = port.readBytes(buf, buf.length); // вернёт управление не позже timeout
        if (read < buf.length) {
            throw new SerialPortException("Прочитано " + read + " из " + responseLength + " байт");
        }
        return buf;
    }
}

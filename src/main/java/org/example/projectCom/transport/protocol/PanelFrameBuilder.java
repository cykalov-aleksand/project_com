package org.example.projectCom.transport.protocol;

import org.springframework.stereotype.Component;


@Component
public class PanelFrameBuilder {
    private static final int HEADER_LEN = 6;

      /**
     * Кадр записи: payload уже содержит ключ МК в нулевом байте,
     * дальше — данные. Отправляем как есть.
     */
    public byte[] buildWrite(byte[] payload) {
        if (payload == null || payload.length < HEADER_LEN) {
            throw new IllegalArgumentException(
                    "Payload слишком короткий: первые 6 байт (ключ + заголовок) обязательны");
        }
        return payload;
    }

}

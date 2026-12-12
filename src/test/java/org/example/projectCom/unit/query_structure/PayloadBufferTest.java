package org.example.projectCom.unit.query_structure;

import org.example.projectCom.domain.constant.OutputOption;
import org.example.projectCom.message.FildSpec;
import org.example.projectCom.message.FildType;
import org.example.projectCom.message.MessageStructure;
import org.example.projectCom.message.PayloadBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

class PayloadBufferTest {

    private static final int OFF_KEY = 0;      // key(1) → 0
    private static final int OFF_FREQ = 1;     // freq(2) → 1
    private static final int OFF_OUTPUTS = 3;  // outputs(5) → 3
    private static final int TOTAL_SIZE = 8;   // 1 + 2 + 5

    private PayloadBuffer buffer;

    @BeforeEach
    void setUp() {
        buffer = new PayloadBuffer(struct());
    }

    private MessageStructure struct() {
        return new MessageStructure("test-frame", List.of(
                new FildSpec("key",     FildType.UNIT8,          1),
                new FildSpec("freq",    FildType.UNIT16,         2),
                new FildSpec("outputs", FildType.OUTPUTS_BITMASK, 5)));
    }

    // ---------- putUInt8 ----------

    @Test
    @DisplayName("putUInt8 пишет байт по имени поля, соседние байты не трогает")
    void putUInt8WritesExactlyOneByte() {
        buffer.putUInt8("key", 0x05);

        byte[] data = buffer.build();
        assertEquals((byte) 0x05, data[OFF_KEY]);
        assertEquals(0, data[OFF_FREQ]);
        assertEquals(0, data[OFF_FREQ + 1]);
        assertEquals(0, data[OFF_OUTPUTS]);
    }

    @Test
    @DisplayName("putUInt8 обрезает значение по нижнему байту (300 → 0x2C)")
    void putUInt8TruncatesToLowByte() {
        buffer.putUInt8("key", 300); // 0x12C → нижний байт 0x2C

        assertEquals((byte) 0x2C, buffer.build()[OFF_KEY]);
    }

    @Test
    @DisplayName("putKey кладёт значение в поле key")
    void putKeyWritesKeyField() {
        buffer.putKey(0x0A);

        assertEquals((byte) 0x0A, buffer.build()[OFF_KEY]);
    }

    // ---------- putUInt16 ----------

    @Test
    @DisplayName("putUInt16: младший байт первым (little-endian, как в текущем коде)")
    void putUInt16IsLittleEndian() {
        // Фиксирует фактическое поведение кода: комментарий в PayloadBuffer утверждает
        // big-endian и противоречит коду. После сверки с протоколом железа:
        // либо правим комментарий, либо код — тест покажет, какой порядок закреплён.
        buffer.putUInt16("freq", 0x1234);

        byte[] data = buffer.build();
        assertEquals((byte) 0x34, data[OFF_FREQ]);     // младший — первым
        assertEquals((byte) 0x12, data[OFF_FREQ + 1]); // старший — вторым
        assertEquals(0, data[OFF_KEY]);
        assertEquals(0, data[OFF_OUTPUTS]);
    }

    @Test
    @DisplayName("putUInt16: граничные значения 0 и 0xFFFF")
    void putUInt16Boundaries() {
        buffer.putUInt16("freq", 0xFFFF);
        byte[] data = buffer.build();
        assertEquals((byte) 0xFF, data[OFF_FREQ]);
        assertEquals((byte) 0xFF, data[OFF_FREQ + 1]);

        PayloadBuffer fresh = new PayloadBuffer(struct());
        fresh.putUInt16("freq", 0);
        assertEquals(0, fresh.build()[OFF_FREQ]);
        assertEquals(0, fresh.build()[OFF_FREQ + 1]);
    }

    // ---------- putOutputs ----------

    @Test
    @DisplayName("putOutputs: пустой список — все 5 байтов нулевые")
    void putOutputsEmptyList() {
        buffer.putOutputs(List.of());

        byte[] data = buffer.build();
        for (int i = 0; i < 5; i++) {
            assertEquals(0, data[OFF_OUTPUTS + i], "байт " + i + " должен быть нулевым");
        }
    }

    @Test
    @DisplayName("putOutputs: OUTPUT_1 → бит 0 первого байта")
    void putOutputsSingleBitInFirstByte() {
        buffer.putOutputs(List.of(OutputOption.OUTPUT_1));

        byte[] data = buffer.build();
        assertEquals((byte) 0x01, data[OFF_OUTPUTS]);
        for (int i = 1; i < 5; i++) {
            assertEquals(0, data[OFF_OUTPUTS + i]);
        }
    }

    @Test
    @DisplayName("putOutputs: OUTPUT_1 и OUTPUT_10 — биты в разных байтах (1-й и 2-й)")
    void putOutputsBitsAcrossBytes() {
        // OUTPUT_10: byteIndex=2 (второй байт поля), bitMask=0x02 → бит 1
        buffer.putOutputs(List.of(OutputOption.OUTPUT_1, OutputOption.OUTPUT_10));

        byte[] data = buffer.build();
        assertEquals((byte) 0x01, data[OFF_OUTPUTS]); // байт 1 поля: бит 0
        assertEquals((byte) 0x02, data[OFF_OUTPUTS + 1]); // байт 2 поля: бит 1
        for (int i = 2; i < 5; i++) {
            assertEquals(0, data[OFF_OUTPUTS + i]);
        }
    }

    @Test
    @DisplayName("putOutputs: OUTPUT_40 — последний байт, старший бит")
    void putOutputsLastBit() {
        // OUTPUT_40: byteIndex=5 (пятый байт поля), bitMask=0x80 → бит 7
        buffer.putOutputs(List.of(OutputOption.OUTPUT_40));

        byte[] data = buffer.build();
        assertEquals(0, data[OFF_OUTPUTS + 3]);
        assertEquals((byte) 0x80, data[OFF_OUTPUTS + 4]);
    }

    @Test
    @DisplayName("putOutputs: повторный вызов накапливает биты, а не затирает")
    void putOutputsAccumulates() {
        buffer.putOutputs(List.of(OutputOption.OUTPUT_1));
        buffer.putOutputs(List.of(OutputOption.OUTPUT_2));

        assertEquals((byte) 0x03, buffer.build()[OFF_OUTPUTS]);
    }

    @Test
    @DisplayName("putOutputs: один выход из первого байта — ровно один бит")
    void putOutputsByte1VsByteIndex() {
        // Проверка тонкого места: byteIndex в OutputOption — 1-базовый (1..5),
        // а формула в коде — bit/8 — 0-базовый. Для OUTPUT_1 (byteIndex=1):
        // byIndex(0) — тот же элемент, бит 0 первого байта поля.
        buffer.putOutputs(List.of(Objects.requireNonNull(OutputOption.byIndex(0))));

        assertEquals((byte) 0x01, buffer.build()[OFF_OUTPUTS]);
    }

    // ---------- offsetOf ----------

    @Test
    @DisplayName("Неизвестное имя поля — IllegalArgumentException")
    void unknownFieldThrows() {
        assertThrows(IllegalArgumentException.class,
                () -> buffer.putUInt8("нет_такого", 1));
    }

    @Test
    @DisplayName("offsetOf для несуществующего поля содержит имя поля и имя структуры")
    void unknownFieldMessageIsHelpful() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> buffer.putUInt8("нет_такого", 1));

        assertTrue(e.getMessage().contains("нет_такого"));
        assertTrue(e.getMessage().contains("test-frame"));
    }

    // ---------- build ----------

    @Test
    @DisplayName("build возвращает массив длины totalSize")
    void buildReturnsFullSize() {
        assertEquals(TOTAL_SIZE, buffer.build().length);
    }
    @Test
    @DisplayName("FildSpec с нулевым или отрицательным размером — IllegalArgumentException")
    void fieldSpecInvalidSizeThrows() {
        IllegalArgumentException e1 = assertThrows(IllegalArgumentException.class,
                () -> new FildSpec("bad", FildType.UNIT8, 0));
        IllegalArgumentException e2 = assertThrows(IllegalArgumentException.class,
                () -> new FildSpec("bad", FildType.UNIT16, -5));

        assertTrue(e1.getMessage().contains("bad"));
        assertTrue(e2.getMessage().contains("bad"));
    }
}

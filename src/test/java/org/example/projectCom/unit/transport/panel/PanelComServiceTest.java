package org.example.projectCom.unit.transport.panel;

import org.example.projectCom.transport.TransportRouter;
import org.example.projectCom.transport.panel.PanelComService;
import org.example.projectCom.transport.panel.PanelTransport;
import org.example.projectCom.transport.protocol.ExchangeStatus;
import org.example.projectCom.transport.protocol.PanelExchangeResult;
import org.example.projectCom.domain.dto.PanelDto;
import org.example.projectCom.domain.constant.PanelNameOption;
import org.example.projectCom.domain.service.OutputUtils;
import org.example.projectCom.domain.service.panelService.cacheServicePanel.PanelServiceCache;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PanelComServiceTest {

    private static final Long OBJECT_ID = 10L;


    private static final PanelNameOption GENERATOR = PanelNameOption.PANEL_GENERATION_1;
    @Mock
    private PanelServiceCache cache;
    @Mock
    private TransportRouter transportRouter;
    @Mock
    private PanelTransport transport;

    private PanelComService service;

    @BeforeEach
    void setUp() {
        service = new PanelComService(cache, transportRouter);
    }

    // ---------- Вспомогательное ----------

    /**
     * Адаптируй под свой способ создания PanelDto: конструктор, builder или сеттеры.
     */
    private PanelDto panel(Long id, PanelNameOption type, String condition) {
        PanelDto dto = new PanelDto();
        dto.setId(id);
        dto.setNameElement(type);
        dto.setListCondition(condition);
        return dto;
    }

    /**
     * Одиночный успешный обмен для указанной панели.
     */
    private void stubDelivered(Long panelId) {
        when(transportRouter.current()).thenReturn(transport);
        when(transport.writePanelAsync(eq(panelId), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        PanelExchangeResult.delivered(panelId, new byte[]{1}, new byte[]{1})));
    }

    // ---------- question(): базовые проверки ----------

    @Test
    @DisplayName("question: панель не найдена — транспорт не трогаем")
    void question_panelNotFound() {
        when(cache.getPanelDtoById(1L)).thenReturn(null);

        assertEquals("Панель не найдена", service.question(1L, OBJECT_ID));
        verifyNoInteractions(transportRouter);
    }

    @Test
    @DisplayName("question: панель не настроена (условие пусто) — транспорт не трогаем")
    void question_panelNotConfigured() {
        when(cache.getPanelDtoById(1L))
                .thenReturn(panel(1L, PanelNameOption.PANEL_OUTPUT_SWITCHING, null));

        assertEquals("Панель не настроена", service.question(1L, OBJECT_ID));
        verifyNoInteractions(transportRouter);
    }

    @Test
    @DisplayName("question: для объекта нет панелей — транспорт не трогаем")
    void question_noPanelsForObject() {
        when(cache.getPanelDtoById(1L))
                .thenReturn(panel(1L, PanelNameOption.PANEL_OUTPUT_SWITCHING, "0x55"));
        when(cache.findPanelsIdObject(OBJECT_ID)).thenReturn(null);

        assertEquals("Не найдены панели для объекта " + OBJECT_ID, service.question(1L, OBJECT_ID));
        verifyNoInteractions(transportRouter);
    }

    // ---------- question(): цепочка отправки ----------

    @Test
    @DisplayName("question: панель вывода — отправляется одна, итог успешный")
    void question_outputPanelAlone() {
        when(cache.getPanelDtoById(1L))
                .thenReturn(panel(1L, PanelNameOption.PANEL_OUTPUT_SWITCHING, "0x55"));
        when(cache.findPanelsIdObject(OBJECT_ID))
                .thenReturn(List.of(panel(1L, PanelNameOption.PANEL_OUTPUT_SWITCHING, "0x55")));
        stubDelivered(1L);

        try (MockedStatic<OutputUtils> utils = mockStatic(OutputUtils.class)) {
            utils.when(() -> OutputUtils.fromJsonbHex(anyString()))
                    .thenReturn(new byte[]{0x01});

            String result = service.question(1L, OBJECT_ID);

            assertEquals("Передано (все панели в цепочке успешно обработаны)", result);
        }
        verify(transport, times(1)).writePanelAsync(eq(1L), any());
    }

    @Test
    @DisplayName("question: генератор — порядок вывод → синхронизация → генератор")
    void question_generatorChainOrder() {
        PanelDto output = panel(1L, PanelNameOption.PANEL_OUTPUT_SWITCHING, "0x55");
        PanelDto sync = panel(2L, PanelNameOption.PANEL_SYNCHRONIZATION, "0x66");
        PanelDto gen = panel(3L, GENERATOR, "0x77");
        when(cache.getPanelDtoById(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            return id == 1L ? output : id == 2L ? sync : gen;
        });
        when(cache.findPanelsIdObject(OBJECT_ID)).thenReturn(List.of(gen, output, sync));
        stubDelivered(1L);
        when(transport.writePanelAsync(eq(2L), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        PanelExchangeResult.delivered(2L, new byte[]{2}, new byte[]{2})));
        when(transport.writePanelAsync(eq(3L), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        PanelExchangeResult.delivered(3L, new byte[]{3}, new byte[]{3})));

        try (MockedStatic<OutputUtils> utils = mockStatic(OutputUtils.class)) {
            utils.when(() -> OutputUtils.fromJsonbHex(anyString()))
                    .thenReturn(new byte[]{0x01});

            String result = service.question(3L, OBJECT_ID);

            assertEquals("Передано (все панели в цепочке успешно обработаны)", result);
        }
        // ключ всего сервиса — порядок отправки
        InOrder inOrder = inOrder(transport);
        inOrder.verify(transport).writePanelAsync(eq(1L), any());
        inOrder.verify(transport).writePanelAsync(eq(2L), any());
        inOrder.verify(transport).writePanelAsync(eq(3L), any());
    }

    @Test
    @DisplayName("question: генератор без соседних панелей — отправляется только он")
    void question_generatorWithoutNeighbours() {
        when(cache.getPanelDtoById(3L)).thenReturn(panel(3L, GENERATOR, "0x77"));
        when(cache.findPanelsIdObject(OBJECT_ID))
                .thenReturn(List.of(panel(3L, GENERATOR, "0x77")));
        stubDelivered(3L);

        try (MockedStatic<OutputUtils> utils = mockStatic(OutputUtils.class)) {
            utils.when(() -> OutputUtils.fromJsonbHex(anyString()))
                    .thenReturn(new byte[]{0x01});

            assertEquals("Передано (все панели в цепочке успешно обработаны)",
                    service.question(3L, OBJECT_ID));
        }
        verify(transport, times(1)).writePanelAsync(eq(3L), any());
    }

    // ---------- question(): неуспехи ----------

    @Test
    @DisplayName("question: транспорт вернул NO_RESPONSE — итог «Не передано» с сообщением")
    void question_transportFailure() {
        when(cache.getPanelDtoById(1L))
                .thenReturn(panel(1L, PanelNameOption.PANEL_OUTPUT_SWITCHING, "0x55"));
        when(cache.findPanelsIdObject(OBJECT_ID))
                .thenReturn(List.of(panel(1L, PanelNameOption.PANEL_OUTPUT_SWITCHING, "0x55")));
        when(transportRouter.current()).thenReturn(transport);
        when(transport.writePanelAsync(eq(1L), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        PanelExchangeResult.failure(1L, ExchangeStatus.NO_RESPONSE, null,
                                "Агент не подключён")));

        try (MockedStatic<OutputUtils> utils = mockStatic(OutputUtils.class)) {
            utils.when(() -> OutputUtils.fromJsonbHex(anyString()))
                    .thenReturn(new byte[]{0x01});

            String result = service.question(1L, OBJECT_ID);

            assertTrue(result.startsWith("Не передано:"));
            assertTrue(result.contains("ошибка: Агент не подключён"));
        }
    }

    @Test
    @DisplayName("question: будущее обмена упало — ветка «исключение», итог «Не передано»")
    void question_transportFutureFails() {
        when(cache.getPanelDtoById(1L))
                .thenReturn(panel(1L, PanelNameOption.PANEL_OUTPUT_SWITCHING, "0x55"));
        when(cache.findPanelsIdObject(OBJECT_ID))
                .thenReturn(List.of(panel(1L, PanelNameOption.PANEL_OUTPUT_SWITCHING, "0x55")));
        when(transportRouter.current()).thenReturn(transport);
        when(transport.writePanelAsync(eq(1L), any()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("порт отвалился")));

        try (MockedStatic<OutputUtils> utils = mockStatic(OutputUtils.class)) {
            utils.when(() -> OutputUtils.fromJsonbHex(anyString()))
                    .thenReturn(new byte[]{0x01});

            String result = service.question(1L, OBJECT_ID);

            assertTrue(result.startsWith("Не передано:"));
            assertTrue(result.contains("исключение"));
        }
    }

    // ---------- sendObjectPanels(): порядок для всего объекта ----------

    @Test
    @DisplayName("sendObjectPanels: панелей нет — короткий ответ, транспорт не трогаем")
    void sendObjectPanels_noPanels() {
        when(cache.findPanelsIdObject(OBJECT_ID)).thenReturn(List.of());

        assertEquals("Не найдены панели для объекта " + OBJECT_ID,
                service.sendObjectPanels(OBJECT_ID));
        verifyNoInteractions(transportRouter);
    }

    @Test
    @DisplayName("sendObjectPanels: порядок вывод → синхронизация → остальные; часть упала — «частично»")
    void sendObjectPanels_orderAndPartialFailure() {
        PanelDto output = panel(1L, PanelNameOption.PANEL_OUTPUT_SWITCHING, "0x55");
        PanelDto sync = panel(2L, PanelNameOption.PANEL_SYNCHRONIZATION, "0x66");
        PanelDto gen = panel(3L, GENERATOR, "0x77");
        // в кэше панели лежат «вперемешку» — сервис обязан выстроить их сам
        when(cache.findPanelsIdObject(OBJECT_ID)).thenReturn(List.of(gen, sync, output));
        when(cache.getPanelDtoById(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            return id == 1L ? output : id == 2L ? sync : gen;
        });
        when(transportRouter.current()).thenReturn(transport);
        when(transport.writePanelAsync(eq(1L), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        PanelExchangeResult.delivered(1L, new byte[]{1}, new byte[]{1})));
        // синхронизация не прошла — из-за неё итог «частично»
        when(transport.writePanelAsync(eq(2L), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        PanelExchangeResult.failure(2L, ExchangeStatus.NO_RESPONSE, null, "таймаут")));
        when(transport.writePanelAsync(eq(3L), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        PanelExchangeResult.delivered(3L, new byte[]{3}, new byte[]{3})));

        try (MockedStatic<OutputUtils> utils = mockStatic(OutputUtils.class)) {
            utils.when(() -> OutputUtils.fromJsonbHex(anyString()))
                    .thenReturn(new byte[]{0x01});

            String result = service.sendObjectPanels(OBJECT_ID);

            assertTrue(result.startsWith("Передано частично:"));
            assertTrue(result.contains("ошибка: таймаут"));
        }
        InOrder inOrder = inOrder(transport);
        inOrder.verify(transport).writePanelAsync(eq(1L), any());
        inOrder.verify(transport).writePanelAsync(eq(2L), any());
        inOrder.verify(transport).writePanelAsync(eq(3L), any());
    }
}

package org.example.projectCom.transport.panel;

import lombok.RequiredArgsConstructor;
import org.example.projectCom.domain.dto.PanelDto;
import org.example.projectCom.transport.protocol.ExchangeStatus;
import org.example.projectCom.transport.protocol.PanelExchangeResult;
import org.example.projectCom.domain.constant.PanelNameOption;
import org.example.projectCom.domain.service.OutputUtils;
import org.example.projectCom.domain.service.panelService.cacheServicePanel.PanelServiceCache;
import org.example.projectCom.transport.TransportRouter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;


@Service
@RequiredArgsConstructor
public class PanelComService {
    private static final Logger logger = LoggerFactory.getLogger(PanelComService.class);
    private final PanelServiceCache panelServiceCache;
    private final TransportRouter transportRouter;

    /**
     * Реальная отправка с учётом протокола (цепочки панелей).
     * Логика:
     * - Если выбран ГЕНЕРАТОР: сначала Панель синхронизации, затем сам генератор.
     * - Если выбрана СИНХРОНИЗАЦИЯ: сначала Панель коммутации выходов, затем синхронизация.
     * - Если ВЫВОД (коммутация): только её.
     */

    public String question(Long panelId, Long objectId) {
        PanelDto currentPanel = panelServiceCache.getPanelDtoById(panelId);

        // Базовая проверка текущей панели
        if (currentPanel == null) {
            return "Панель не найдена";
        }
        if (currentPanel.getListCondition() == null || currentPanel.getListCondition().isBlank()) {
            return "Панель не настроена";
        }

        // Получаем все панели для этого объекта, чтобы найти нужные по типу
        List<PanelDto> allPanels = panelServiceCache.findPanelsIdObject(objectId);
        if (allPanels == null || allPanels.isEmpty()) {
            return "Не найдены панели для объекта " + objectId;
        }

        // Строим порядок отправки
        List<Long> sendOrder = buildSendOrder(currentPanel, allPanels);

        StringBuilder logText = new StringBuilder();
        boolean allOk = true;

        for (Long idToSend : sendOrder) {
            allOk &= sendPanel(idToSend, logText);
        }
        if (allOk) {
            return "Передано (все панели в цепочке успешно обработаны)";
        } else {
            return "Не передано: " + logText;
        }
    }


    /**
     * Формирует список ID панелей в правильном порядке отправки.
     */
    private List<Long> buildSendOrder(PanelDto current, List<PanelDto> allPanels) {
        List<Long> order = new ArrayList<>();
        PanelNameOption currentType = current.getNameElement();

        Long outputId = findPanelIdByType(allPanels, PanelNameOption.PANEL_OUTPUT_SWITCHING);
        Long syncId = findPanelIdByType(allPanels, PanelNameOption.PANEL_SYNCHRONIZATION);

        // Для ГЕНЕРАТОРА: вывод → синхронизация → генератор
        if (currentType.isGeneratorType()) {
            if (outputId != null) {
                order.add(outputId);
            }
            if (syncId != null) {
                order.add(syncId);
            }
            order.add(current.getId());
        }

        // Для СИНХРОНИЗАЦИИ: вывод → синхронизация
        else if (currentType == PanelNameOption.PANEL_SYNCHRONIZATION) {
            if (outputId != null) {
                order.add(outputId);
            }
            order.add(current.getId());
        }

        // Для ВЫВОДА: только вывод
        else {
            order.add(current.getId());
        }

        return order;
    }

    /**
     * Вспомогательный метод: находит ID панели по её типу (PanelNameOption)
     */
    private Long findPanelIdByType(List<PanelDto> panels, PanelNameOption targetType) {
        return panels.stream()
                .filter(p -> p.getNameElement() == targetType)
                .findFirst()
                .map(PanelDto::getId)
                .orElse(null);
    }

    /**
     * Отправляет все панели объекта в правильном порядке:
     * 1. Панель вывода
     * 2. Панель синхронизации
     * 3. Остальные панели (генераторы и др.)
     */
    public String sendObjectPanels(Long objectId) {
        List<PanelDto> allPanels = panelServiceCache.findPanelsIdObject(objectId);
        if (allPanels == null || allPanels.isEmpty()) {
            return "Не найдены панели для объекта " + objectId;
        }

        // Сначала формируем порядок — это чистая логика, без отправки
        List<Long> order = buildObjectOrder(allPanels);

        StringBuilder logText = new StringBuilder();
        boolean allOk = true;

        for (Long idToSend : order) {
            allOk &= sendPanel(idToSend, logText);
        }
        return allOk
                ? "Передано (все панели объекта успешно обработаны)"
                : "Передано частично: " + logText;
    }

    /**
     * Формирует порядок отправки панелей для всего объекта:
     * - Панель вывода (если есть)
     * - Панель синхронизации (если есть)
     * - Все остальные панели по порядку (можно добавить сортировку)
     */
    private List<Long> buildObjectOrder(List<PanelDto> panels) {
        List<Long> order = new ArrayList<>();

        Long outputId = findPanelIdByType(panels, PanelNameOption.PANEL_OUTPUT_SWITCHING);
        Long syncId = findPanelIdByType(panels, PanelNameOption.PANEL_SYNCHRONIZATION);

        if (outputId != null) {
            order.add(outputId);
        }
        if (syncId != null) {
            order.add(syncId);
        }

        // Добавляем все остальные панели.
        // Если важен строгий порядок генераторов — можно отсортировать panels перед этим циклом.
        for (PanelDto p : panels) {
            if (p.getId().equals(outputId) || p.getId().equals(syncId)) {
                continue; // уже добавили
            }
            order.add(p.getId());
        }
        return order;
    }

    /**
     * Отправляет одну панель и добавляет результат в logText.
     *
     * @return true, если панель доставлена успешно
     */
    private boolean sendPanel(Long idToSend, StringBuilder logText) {
        PanelDto target = panelServiceCache.getPanelDtoById(idToSend);
        if (target == null) {
            logText.append("Панель ID ").append(idToSend).append(" не найдена; ");
            return false;
        }
        if (target.getListCondition() == null || target.getListCondition().isBlank()) {
            logText.append(target.getNameElement().getDisplayName()).append(" не настроена; ");
            return false;
        }

        byte[] payload = OutputUtils.fromJsonbHex(target.getListCondition());
        logger.info("Отправка панели: {} (ID={}) -> {}",
                target.getNameElement().getDisplayName(), idToSend, Arrays.toString(payload));
        try {
            // .join() ждёт реальный ответ от порта
            PanelExchangeResult result = transportRouter.current().writePanelAsync(idToSend, payload).join();
            if (result.status() == ExchangeStatus.DELIVERED) {
                logText.append(target.getNameElement().getDisplayName()).append(" OK; ");
                return true;
            }
            logText.append(target.getNameElement().getDisplayName())
                    .append(" ошибка: ").append(result.message()).append("; ");
            return false;
        } catch (Exception e) {
            logText.append(target.getNameElement().getDisplayName())
                    .append(" исключение: ").append(e.getMessage()).append("; ");
            return false;
        }
    }
}
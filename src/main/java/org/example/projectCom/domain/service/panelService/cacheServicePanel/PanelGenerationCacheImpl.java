package org.example.projectCom.domain.service.panelService.cacheServicePanel;

import lombok.RequiredArgsConstructor;
import org.example.projectCom.domain.dto.PanelDto;
import org.example.projectCom.domain.constant.OutputOption;
import org.example.projectCom.domain.model.Panels;
import org.example.projectCom.domain.service.OutputUtils;
import org.example.projectCom.domain.service.panelService.service.PanelsService;
import org.example.projectCom.errors.NoFreeOutputsException;
import org.example.projectCom.domain.service.panelService.PanelGeneration;
import org.example.projectCom.errors.PanelValidationException;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;

@Service
@Primary
@RequiredArgsConstructor
public class PanelGenerationCacheImpl implements PanelGeneration {
    private final PanelsService panelsService;
    private final PanelServiceCache cachePanelService;

    @Transactional
    public Panels save(Long panelId, List<String> outputs) {
        // валидация типа панели — по DTO из кэша, без похода в БД
        PanelDto panelDto = cachePanelService.getPanelDtoById(panelId);
        if (!panelDto.getNameElement().isGeneratorType()) {
            throw new IllegalArgumentException("Панель не является панелью генератора");
        }

        List<OutputOption> selected = OutputUtils.parseSelectedOutputs(outputs);
        List<OutputOption> free = cachePanelService.listCheckboxPanelId(
                panelDto.getObjectId(), panelId);

        if (free.isEmpty()) {
            throw new NoFreeOutputsException(
                    "Конфигурация не сохранена: свободных выходов нет — панель осталась ненастроенной. " +
                            "Освободите канал на другой панели и повторите сохранение");
        }
        if (selected.isEmpty()) {
            throw new PanelValidationException(
                    "Конфигурация не сохранена: должен быть хотя бы один выбранный выход");
        }

        panelsService.assertAllowed(selected, new HashSet<>(free),
                "Выбраны занятые другими панелями выходы");

        // живая сущность для записи — только из БД
        Panels panel = panelsService.getPanelById(panelId);

        // objectId передаём явно: persist сбросит кэш по нему, не трогая ленивую связь
        return cachePanelService.persist(panel,
                OutputUtils.buildGeneratorPayload(panelDto.getNameElement(), selected),
                panelDto.getObjectId());
    }

    @Override
    public Long delete(Long panelId) {
        return cachePanelService.deletePanel(panelId);
    }
}


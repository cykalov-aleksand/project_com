package org.example.projectCom.domain.mapper;


import org.example.projectCom.domain.dto.PanelDto;
import org.example.projectCom.domain.model.Panels;
import org.springframework.stereotype.Component;

@Component
public class PanelsMapperDto {

    public PanelDto toDto(Panels object) {
        if (object == null) {
            return null;
        }

        PanelDto dto = new PanelDto();
        dto.setId(object.getId());
        dto.setNameElement(object.getNameElement());
        dto.setObjectId(object.getObject().getId());
        dto.setListCondition(object.getOutputsJsonString());
        return dto;
    }
}

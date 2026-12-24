package org.example.projectCom.integration.repository;

import org.example.projectCom.domain.model.EquipmentObject;
import org.example.projectCom.domain.repository.ObjectRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@ActiveProfiles("test")
public class PanelRepositoryTest {
    @Autowired
    private ObjectRepository objectRepository;

    /**
     * Тест подтверждает корректность схемы БД и загрузку тестовых данных через data.sql,
     * что является необходимым условием для последующих интеграционных тестов с WebSocket-агентами
      */
    @Test
    void EquipmentObjectRepositoryTest(){
        List<EquipmentObject> all=objectRepository.findAll();
        assertEquals(1,all.size(),"Ожидаем ровно одну тестовую запись из data.sql");
        EquipmentObject obj=all.getFirst();
        assertEquals("Test object Full",obj.getName());
    }
}

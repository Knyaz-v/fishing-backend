package com.fishing.backend.weather;

import com.fishing.backend.TestcontainersConfiguration;
import com.fishing.backend.waterbody.WaterBodyEntity;
import com.fishing.backend.waterbody.WaterBodyRepository;
import com.fishing.backend.waterbody.WaterType;
import com.fishing.backend.waterbody.AccessType;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.GeometryFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class WeatherControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private WaterBodyRepository waterBodyRepo;

    @Test
    void getForecast_forPublishedWaterBody_returns200() throws Exception {
        WaterBodyEntity waterBody = new WaterBodyEntity();
        waterBody.update(
                "Тестовое озеро", "test-lake", WaterType.LAKE,
                new GeometryFactory().createPoint(new org.locationtech.jts.geom.Coordinate(61.38, 55.08)),
                "Описание", "Челябинск", AccessType.FREE, "Бесплатно",
                true, "Парковка", "Правила", "test", true, null
        );
        waterBodyRepo.save(waterBody);

        mockMvc.perform(get("/api/v1/water-bodies/" + waterBody.getId() + "/weather"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waterBodyId").value(waterBody.getId()))
                .andExpect(jsonPath("$.waterBodyName").value("Тестовое озеро"))
                .andExpect(jsonPath("$.current").exists())
                .andExpect(jsonPath("$.days").isArray())
                .andExpect(jsonPath("$.days.length()").value(7));
    }

    @Test
    void getForecast_forDraftWaterBody_returns404() throws Exception {
        WaterBodyEntity waterBody = new WaterBodyEntity();
        waterBody.update(
                "Черновик", "draft-lake", WaterType.LAKE,
                new GeometryFactory().createPoint(new org.locationtech.jts.geom.Coordinate(61.38, 55.08)),
                null, null, AccessType.UNKNOWN, null,
                null, null, null, null, false, null
        );
        waterBodyRepo.save(waterBody);

        mockMvc.perform(get("/api/v1/water-bodies/" + waterBody.getId() + "/weather"))
                .andExpect(status().isNotFound());
    }
}
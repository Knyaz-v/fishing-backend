package com.fishing.backend.weather;

import com.fishing.backend.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OpenMeteoWeatherServiceTest {

    @Autowired
    private OpenMeteoWeatherService weatherService;

    @Test
    void getWeatherSnapshot_withInvalidCoordinates_returnsNull() {
        // Координаты за пределами Земли — API вернёт ошибку, сервис должен вернуть null
        String result = weatherService.getWeatherSnapshot(999, 999, LocalDateTime.now());
        assertThat(result).isNull();
    }

    @Test
    void getWeatherForecast_withInvalidCoordinates_returnsNull() {
        String result = weatherService.getWeatherForecast(999, 999, LocalDate.now(), LocalDate.now().plusDays(6));
        assertThat(result).isNull();
    }

    @Test
    void getCurrentKpIndex_returnsNullOrValidValue() {
        // Kp-индекс либо null (если NOAA недоступен), либо валидное число 0–9
        Double result = weatherService.getCurrentKpIndex();
        if (result != null) {
            assertThat(result).isBetween(0.0, 9.0);
        }
    }
}
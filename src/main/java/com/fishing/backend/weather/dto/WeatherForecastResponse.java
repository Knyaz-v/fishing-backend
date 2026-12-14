package com.fishing.backend.weather.dto;

import java.time.LocalDate;
import java.util.List;

// DTO ответа с текущей погодой и прогнозом по дням и частям суток
public record WeatherForecastResponse(
        Long waterBodyId,
        String waterBodyName,
        CurrentWeather current,
        List<DayForecast> days
) {
    // Текущее состояние погоды на момент запроса
    public record CurrentWeather(
            Double temperature,
            Double feelsLike,
            String description,
            Double windSpeed,
            String windDirection,
            Integer humidity,
            Integer pressure,
            Double kpIndex
    ) {}

    // Прогноз на один календарный день
    public record DayForecast(
            String label,
            LocalDate date,
            List<DailyPart> parts
    ) {}

    // Срез погоды для конкретной части суток (утро, день, вечер, ночь)
    public record DailyPart(
            String partName,
            Double temperature,
            String description,
            Double windSpeed,
            String windDirection,
            Integer humidity,
            Integer pressure,
            Double kpIndex
    ) {}
}
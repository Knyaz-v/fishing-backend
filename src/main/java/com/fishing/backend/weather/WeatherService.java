package com.fishing.backend.weather;

import java.time.LocalDate;
import java.time.LocalDateTime;

public interface WeatherService {
    /**
     * Получает снимок погоды для указанных координат и времени.
     * Возвращает JSON-строку (для сохранения в catches.weather) или null, если не удалось.
     */
    String getWeatherSnapshot(double lat, double lon, LocalDateTime dateTime);

    // Запрашивает почасовой и текущий прогноз погоды за заданный диапазон дат
    String getWeatherForecast(double lat, double lon, LocalDate startDate, LocalDate endDate);

    // Возвращает актуальный планетарный Kp-индекс или null, если данные недоступны
    Double getCurrentKpIndex();

    // Возвращает снимок погоды на момент caughtAt
    String getWeatherSnapshotAtTime(double lat, double lon, LocalDateTime dateTime);
}
